package dev.jordond.filmstrip.ffmpeg.internal.motion

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.MotionFigures
import dev.jordond.filmstrip.transform.internal.MotionLuma
import dev.jordond.filmstrip.transform.internal.motionSizeOf
import kotlin.math.ceil
import kotlin.math.floor

internal class FrameLuma(
  private val format: RawFormat,
  size: Size,
  matrix: String?,
  isFullRange: Boolean,
) {
  private val planes = format.planesOf(size).associateBy { it.kind }
  private val cells = motionSizeOf(size)
  private val weights = LumaWeights.of(matrix)
  private val unit =
    if (isFullRange || RawPlaneKind.Green in planes) {
      255f / ((1 shl format.depth) - 1)
    } else {
      1f / (1 shl (format.depth - Byte.SIZE_BITS))
    }
  private val black = if (isFullRange) 0f else 16f
  private val lumaGain = if (isFullRange) 1f else 255f / 219f
  private val chromaGain = if (isFullRange) 1f else 255f / 224f

  fun of(frame: ByteArray): MotionLuma {
    val alpha = planes[RawPlaneKind.Alpha]
    val codes =
      if (RawPlaneKind.Green in planes) {
        mixed(
          averaged(frame, RawPlaneKind.Red, alpha) to BT709_RED,
          averaged(frame, RawPlaneKind.Green, alpha) to BT709_GREEN,
          averaged(frame, RawPlaneKind.Blue, alpha) to BT709_BLUE,
        )
      } else {
        ycbcrLuma(frame, alpha)
      }
    return MotionLuma(cells.width, cells.height, codes)
  }

  private fun ycbcrLuma(
    frame: ByteArray,
    alpha: RawPlane?,
  ): FloatArray {
    val codes = averaged(frame, RawPlaneKind.Luma, alpha)
    val coverage = alpha?.let { coverageOf(frame, it) }
    for (cell in codes.indices) codes[cell] = (codes[cell] - black * (coverage?.get(cell) ?: 1f)) * lumaGain
    if (weights == LumaWeights.BT709 || RawPlaneKind.ChromaBlue !in planes) return codes
    val blue = averaged(frame, RawPlaneKind.ChromaBlue, null)
    val red = averaged(frame, RawPlaneKind.ChromaRed, null)
    for (cell in codes.indices) {
      val shift = weights.ofBlue * (blue[cell] - CHROMA_ZERO) + weights.ofRed * (red[cell] - CHROMA_ZERO)
      codes[cell] += shift * chromaGain * (coverage?.get(cell) ?: 1f)
    }
    return codes
  }

  private fun mixed(vararg parts: Pair<FloatArray, Float>): FloatArray =
    FloatArray(cells.width * cells.height) { cell ->
      var sum = 0f
      for ((values, weight) in parts) sum += values[cell] * weight
      sum
    }

  private fun coverageOf(
    frame: ByteArray,
    alpha: RawPlane,
  ): FloatArray {
    val opaque = (1 shl format.depth) - 1
    val scale = 1f / (opaque * unit)
    return areaAveraged(alpha, unit) { sampleAt(frame, alpha, it).toFloat() }.also { values ->
      for (cell in values.indices) values[cell] *= scale
    }
  }

  private fun averaged(
    frame: ByteArray,
    kind: RawPlaneKind,
    alpha: RawPlane?,
  ): FloatArray {
    val plane = planes.getValue(kind)
    if (alpha != null) {
      val opaque = ((1 shl format.depth) - 1).toFloat()
      return areaAveraged(plane, unit / opaque) {
        sampleAt(frame, plane, it).toFloat() * sampleAt(frame, alpha, it)
      }
    }
    return if (format.bytesPerSample == 1) {
      areaAveraged(plane, unit) { (frame[plane.offset + it].toInt() and BYTE_MASK).toFloat() }
    } else {
      areaAveraged(plane, unit) { wideSample(frame, plane.offset, it).toFloat() }
    }
  }

  private fun sampleAt(
    frame: ByteArray,
    plane: RawPlane,
    index: Int,
  ): Int =
    if (format.bytesPerSample == 1) {
      frame[plane.offset + index].toInt() and BYTE_MASK
    } else {
      wideSample(frame, plane.offset, index)
    }

  private inline fun areaAveraged(
    plane: RawPlane,
    gain: Float,
    sample: (Int) -> Float,
  ): FloatArray {
    val across = AreaSpans(plane.width, cells.width)
    val down = AreaSpans(plane.height, cells.height)
    val result = FloatArray(cells.width * cells.height)
    val line = FloatArray(cells.width)
    var lineRow = -1
    for (row in 0 until cells.height) {
      for (y in down.first[row]..down.last[row]) {
        if (y != lineRow) {
          lineRow = y
          val start = y * plane.width
          for (column in line.indices) {
            val first = across.first[column]
            val last = across.last[column]
            var sum = sample(start + first) * across.firstShare[column]
            if (last > first) {
              for (x in first + 1 until last) sum += sample(start + x)
              sum += sample(start + last) * across.lastShare[column]
            }
            line[column] = sum
          }
        }
        val share = down.shareOf(row, y)
        for (column in line.indices) result[row * cells.width + column] += line[column] * share
      }
    }
    val scale = gain / (across.length * down.length)
    for (cell in result.indices) result[cell] *= scale
    return result
  }
}

private class AreaSpans(
  samples: Int,
  cells: Int,
) {
  val length = samples.toFloat() / cells
  val first = IntArray(cells)
  val last = IntArray(cells)
  val firstShare = FloatArray(cells)
  val lastShare = FloatArray(cells)

  init {
    for (cell in 0 until cells) {
      val opens = cell.toDouble() * samples / cells
      val closes = (cell + 1.0) * samples / cells
      first[cell] = floor(opens).toInt()
      last[cell] = (ceil(closes).toInt() - 1).coerceAtLeast(first[cell]).coerceAtMost(samples - 1)
      firstShare[cell] = (minOf(closes, first[cell] + 1.0) - opens).toFloat()
      lastShare[cell] = (closes - last[cell]).toFloat()
    }
  }

  fun shareOf(
    cell: Int,
    sample: Int,
  ): Float =
    when (sample) {
      first[cell] -> firstShare[cell]
      last[cell] -> lastShare[cell]
      else -> 1f
    }
}

private data class LumaWeights(
  val ofBlue: Float,
  val ofRed: Float,
) {
  companion object {
    val BT709 = LumaWeights(0f, 0f)

    fun of(matrix: String?): LumaWeights =
      when (matrix) {
        "smpte170m", "bt470bg" -> fromRgb(red = 0.299f, blue = 0.114f)
        "bt2020nc", "bt2020c" -> fromRgb(red = 0.2627f, blue = 0.0593f)
        "smpte240m" -> fromRgb(red = 0.212f, blue = 0.087f)
        "fcc" -> fromRgb(red = 0.30f, blue = 0.11f)
        else -> BT709
      }

    private fun fromRgb(
      red: Float,
      blue: Float,
    ): LumaWeights {
      val green = 1f - red - blue
      return LumaWeights(
        ofBlue = 2 * (1 - blue) * (BT709_BLUE - BT709_GREEN * blue / green),
        ofRed = 2 * (1 - red) * (BT709_RED - BT709_GREEN * red / green),
      )
    }
  }
}

internal fun wideSample(
  frame: ByteArray,
  offset: Int,
  index: Int,
): Int {
  val at = offset + index * 2
  return (frame[at].toInt() and BYTE_MASK) or ((frame[at + 1].toInt() and BYTE_MASK) shl Byte.SIZE_BITS)
}

internal const val BYTE_MASK: Int = 0xFF
private const val CHROMA_ZERO = 128f
private val BT709_RED = MotionFigures.LUMA[0]
private val BT709_GREEN = MotionFigures.LUMA[1]
private val BT709_BLUE = MotionFigures.LUMA[2]

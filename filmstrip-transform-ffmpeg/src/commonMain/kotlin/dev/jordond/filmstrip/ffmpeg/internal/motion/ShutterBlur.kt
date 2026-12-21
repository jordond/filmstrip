package dev.jordond.filmstrip.ffmpeg.internal.motion

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.MotionField
import dev.jordond.filmstrip.transform.internal.SHUTTER_TAPS
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class ShutterBlur(
  private val format: RawFormat,
  size: Size,
) {
  private val planes = format.planesOf(size)
  private val alpha = planes.firstOrNull { it.kind == RawPlaneKind.Alpha }
  private val frameBytes = format.bytesOf(size)

  fun movesAny(
    field: MotionField,
    scale: Double,
  ): Boolean =
    planes.first().let { plane ->
      field.x.any { abs(it * plane.width * scale) >= STILL_PIXELS } ||
        field.y.any { abs(it * plane.height * scale) >= STILL_PIXELS }
    }

  fun bands(
    frame: ByteArray,
    field: MotionField,
    scale: Double,
    into: ByteArray,
  ): List<() -> Unit> {
    require(
      frame.size == frameBytes && into.size == frameBytes,
    ) { "A frame holds ${frame.size} bytes, not $frameBytes." }
    return planes.flatMap { plane ->
      val covers = alpha?.takeIf { plane.kind != RawPlaneKind.Alpha }?.let { coverOf(frame, it, plane) }
      (0 until plane.height step BAND_ROWS).map { top ->
        val rows = top until min(top + BAND_ROWS, plane.height)
        val path = PlanePath(plane, field, scale)
        val band: () -> Unit = {
          when {
            covers != null -> coveredRows(frame, into, plane, rows, path, covers)
            format.bytesPerSample == 1 -> narrowRows(frame, into, plane, rows, path)
            else -> wideRows(frame, into, plane, rows, path)
          }
        }
        band
      }
    }
  }

  private fun narrowRows(
    frame: ByteArray,
    into: ByteArray,
    plane: RawPlane,
    rows: IntRange,
    path: PlanePath,
  ) {
    val pixels = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
    val taps = PlaneTaps(plane)
    for (y in rows) {
      path.openRow(y)
      val start = plane.offset + y * plane.width
      for (x in 0 until plane.width) {
        val stepX = path.stepX[x]
        val stepY = path.stepY[x]
        into[start + x] =
          when {
            stepX == 0 && stepY == 0 -> frame[start + x]
            taps.isInside(x, y, stepX, stepY) -> narrowTaps(pixels, plane, x, y, stepX, stepY)
            else -> taps.clamped(x, y, stepX, stepY) { frame[plane.offset + it].toInt() and BYTE_MASK }.toByte()
          }
      }
    }
  }

  private fun wideRows(
    frame: ByteArray,
    into: ByteArray,
    plane: RawPlane,
    rows: IntRange,
    path: PlanePath,
  ) {
    val pixels = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
    val taps = PlaneTaps(plane)
    for (y in rows) {
      path.openRow(y)
      for (x in 0 until plane.width) {
        val stepX = path.stepX[x]
        val stepY = path.stepY[x]
        val here = y * plane.width + x
        val value =
          when {
            stepX == 0 && stepY == 0 -> wideSample(frame, plane.offset, here)
            taps.isInside(x, y, stepX, stepY) -> wideTaps(pixels, plane, x, y, stepX, stepY)
            else -> taps.clamped(x, y, stepX, stepY) { wideSample(frame, plane.offset, it) }
          }
        writeWide(into, plane.offset, here, value)
      }
    }
  }

  private fun coveredRows(
    frame: ByteArray,
    into: ByteArray,
    plane: RawPlane,
    rows: IntRange,
    path: PlanePath,
    covers: FloatArray,
  ) {
    val width = plane.width
    val wide = format.bytesPerSample == 2

    fun sample(index: Int): Int =
      if (wide) wideSample(frame, plane.offset, index) else frame[plane.offset + index].toInt() and BYTE_MASK

    for (y in rows) {
      path.openRow(y)
      for (x in 0 until width) {
        path.read(x)
        val here = y * width + x
        var value = sample(here)
        if (!path.still) {
          var colour = 0f
          var cover = 0f
          for (tap in 0 until SHUTTER_TAPS) {
            val along = tap / (SHUTTER_TAPS - 1f) - 0.5f
            val tapX = (x + path.x * along).coerceIn(0f, width - 1f)
            val tapY = (y + path.y * along).coerceIn(0f, plane.height - 1f)
            val left = tapX.toInt()
            val top = tapY.toInt()
            val across = tapX - left
            val down = tapY - top
            val upper = top * width + left
            val right = if (left < width - 1) 1 else 0
            val lower = if (top < plane.height - 1) upper + width else upper
            for (corner in 0..3) {
              val index = (if (corner < 2) upper else lower) + if (corner % 2 == 1) right else 0
              val share =
                (if (corner < 2) 1 - down else down) * (if (corner % 2 == 1) across else 1 - across) * covers[index]
              colour += share * sample(index)
              cover += share
            }
          }
          if (cover > 0f) value = (colour / cover).roundToInt()
        }
        if (wide) writeWide(into, plane.offset, here, value) else into[plane.offset + here] = value.toByte()
      }
    }
  }

  private fun coverOf(
    frame: ByteArray,
    alpha: RawPlane,
    plane: RawPlane,
  ): FloatArray {
    val blockX = (alpha.width + plane.width - 1) / plane.width
    val blockY = (alpha.height + plane.height - 1) / plane.height
    return FloatArray(plane.width * plane.height) { index ->
      val left = index % plane.width * blockX
      val top = index / plane.width * blockY
      var sum = 0
      var count = 0
      for (y in top until min(top + blockY, alpha.height)) {
        for (x in left until min(left + blockX, alpha.width)) {
          val at = y * alpha.width + x
          sum +=
            if (format.bytesPerSample ==
              2
            ) {
              wideSample(frame, alpha.offset, at)
            } else {
              frame[alpha.offset + at].toInt() and BYTE_MASK
            }
          count++
        }
      }
      sum.toFloat() / count
    }
  }

  private fun writeWide(
    into: ByteArray,
    offset: Int,
    index: Int,
    value: Int,
  ) {
    val at = offset + index * 2
    into[at] = value.toByte()
    into[at + 1] = (value shr Byte.SIZE_BITS).toByte()
  }
}

private class PlanePath(
  plane: RawPlane,
  private val field: MotionField,
  scale: Double,
) {
  private val toX = (scale * plane.width).toFloat()
  private val toY = (scale * plane.height).toFloat()
  private val rowX = FloatArray(field.width)
  private val rowY = FloatArray(field.width)
  private val rowScale = field.height.toFloat() / plane.height
  private val left = IntArray(plane.width)
  private val share = FloatArray(plane.width)

  val stepX = IntArray(plane.width)
  val stepY = IntArray(plane.width)

  var x = 0f
    private set

  var y = 0f
    private set

  val still: Boolean get() = abs(x) < STILL_PIXELS && abs(y) < STILL_PIXELS

  init {
    val columnScale = field.width.toFloat() / plane.width
    for (column in left.indices) {
      val at = ((column + 0.5f) * columnScale - 0.5f).coerceIn(0f, field.width - 1f)
      left[column] = min(floor(at).toInt(), field.width - 2)
      share[column] = at - left[column]
    }
  }

  fun openRow(row: Int) {
    val at = ((row + 0.5f) * rowScale - 0.5f).coerceIn(0f, field.height - 1f)
    val top = min(floor(at).toInt(), field.height - 2)
    val down = at - top
    for (column in rowX.indices) {
      val upper = top * field.width + column
      val lower = upper + field.width
      rowX[column] = (field.x[upper] * (1 - down) + field.x[lower] * down) * toX
      rowY[column] = (field.y[upper] * (1 - down) + field.y[lower] * down) * toY
    }
    for (column in stepX.indices) {
      read(column)
      stepX[column] = if (still) 0 else (x * TAP_STEP).roundToInt()
      stepY[column] = if (still) 0 else (y * TAP_STEP).roundToInt()
    }
  }

  fun read(column: Int) {
    val cell = left[column]
    val across = share[column]
    x = rowX[cell] + (rowX[cell + 1] - rowX[cell]) * across
    y = rowY[cell] + (rowY[cell + 1] - rowY[cell]) * across
  }
}

private class PlaneTaps(
  private val plane: RawPlane,
) {
  private val endX = (plane.width - 1) shl SUBPIXEL_BITS
  private val endY = (plane.height - 1) shl SUBPIXEL_BITS

  fun isInside(
    x: Int,
    y: Int,
    stepX: Int,
    stepY: Int,
  ): Boolean {
    val atX = (x shl SUBPIXEL_BITS) + HALF_SHARE
    val atY = (y shl SUBPIXEL_BITS) + HALF_SHARE
    val reachX = abs(stepX) * (SHUTTER_TAPS / 2)
    val reachY = abs(stepY) * (SHUTTER_TAPS / 2)
    return atX - reachX >= 0 && atX + reachX < endX && atY - reachY >= 0 && atY + reachY < endY
  }

  inline fun clamped(
    x: Int,
    y: Int,
    stepX: Int,
    stepY: Int,
    sample: (Int) -> Int,
  ): Int {
    val width = plane.width
    var atX = (x shl SUBPIXEL_BITS) + HALF_SHARE - stepX * (SHUTTER_TAPS / 2)
    var atY = (y shl SUBPIXEL_BITS) + HALF_SHARE - stepY * (SHUTTER_TAPS / 2)
    var sum = 0L
    for (tap in 0 until SHUTTER_TAPS) {
      val tapX = max(0, min(atX, endX))
      val tapY = max(0, min(atY, endY))
      val left = tapX shr SUBPIXEL_BITS
      val across = (tapX shr SHARE_BITS) and SHARE_MASK
      val down = (tapY shr SHARE_BITS) and SHARE_MASK
      val upper = (tapY shr SUBPIXEL_BITS) * width + left
      val right = if (left < width - 1) 1 else 0
      val lower = upper + if (tapY < endY) width else 0
      val above = sample(upper) * (SHARES - across) + sample(upper + right) * across
      val below = sample(lower) * (SHARES - across) + sample(lower + right) * across
      sum += above.toLong() * (SHARES - down) + below.toLong() * down
      atX += stepX
      atY += stepY
    }
    return ((sum + TAP_WEIGHT / 2) / TAP_WEIGHT).toInt()
  }
}

private fun narrowTaps(
  pixels: ByteBuffer,
  plane: RawPlane,
  x: Int,
  y: Int,
  stepX: Int,
  stepY: Int,
): Byte {
  val width = plane.width
  val offset = plane.offset
  var atX = (x shl SUBPIXEL_BITS) + HALF_SHARE - stepX * (SHUTTER_TAPS / 2)
  var atY = (y shl SUBPIXEL_BITS) + HALF_SHARE - stepY * (SHUTTER_TAPS / 2)
  var sum = 0
  for (tap in 0 until SHUTTER_TAPS) {
    val upper = offset + (atY shr SUBPIXEL_BITS) * width + (atX shr SUBPIXEL_BITS)
    val across = (atX shr SHARE_BITS) and SHARE_MASK
    val down = (atY shr SHARE_BITS) and SHARE_MASK
    val above = pixels.getShort(upper).toInt()
    val below = pixels.getShort(upper + width).toInt()
    val left = (above and BYTE_MASK) * (SHARES - down) + (below and BYTE_MASK) * down
    val right = ((above shr SHARE_BITS) and BYTE_MASK) * (SHARES - down) + ((below shr SHARE_BITS) and BYTE_MASK) * down
    sum += left * (SHARES - across) + right * across
    atX += stepX
    atY += stepY
  }
  return ((sum + NARROW_WEIGHT / 2) / NARROW_WEIGHT).toByte()
}

private fun wideTaps(
  pixels: ByteBuffer,
  plane: RawPlane,
  x: Int,
  y: Int,
  stepX: Int,
  stepY: Int,
): Int {
  val width = plane.width
  var atX = (x shl SUBPIXEL_BITS) + HALF_SHARE - stepX * (SHUTTER_TAPS / 2)
  var atY = (y shl SUBPIXEL_BITS) + HALF_SHARE - stepY * (SHUTTER_TAPS / 2)
  var sum = 0L
  for (tap in 0 until SHUTTER_TAPS) {
    val upper = plane.offset + ((atY shr SUBPIXEL_BITS) * width + (atX shr SUBPIXEL_BITS)) * 2
    val across = (atX shr SHARE_BITS) and SHARE_MASK
    val down = (atY shr SHARE_BITS) and SHARE_MASK
    val above = pixels.getInt(upper)
    val below = pixels.getInt(upper + width * 2)
    val left = (above and WIDE_MASK) * (SHARES - down) + (below and WIDE_MASK) * down
    val right = (above ushr Short.SIZE_BITS) * (SHARES - down) + (below ushr Short.SIZE_BITS) * down
    sum += left.toLong() * (SHARES - across) + right.toLong() * across
    atX += stepX
    atY += stepY
  }
  return ((sum + TAP_WEIGHT / 2) / TAP_WEIGHT).toInt()
}

private const val STILL_PIXELS = 1f / 256
private const val BAND_ROWS = 64
private const val SUBPIXEL_BITS = 16
private const val SHARE_BITS = 8
private const val SHARES = 256
private const val HALF_SHARE = 1 shl (SHARE_BITS - 1)
private const val SHARE_MASK = SHARES - 1
private val TAP_STEP = (1 shl SUBPIXEL_BITS) / (SHUTTER_TAPS - 1f)
private const val WIDE_MASK = 0xFFFF
private val NARROW_WEIGHT = SHUTTER_TAPS * SHARES * SHARES
private val TAP_WEIGHT = SHUTTER_TAPS.toLong() * SHARES * SHARES

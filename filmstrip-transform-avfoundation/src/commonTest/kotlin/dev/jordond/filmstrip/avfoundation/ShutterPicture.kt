package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.MotionField
import dev.jordond.filmstrip.transform.internal.MotionFigures
import dev.jordond.filmstrip.transform.internal.MotionLuma
import dev.jordond.filmstrip.transform.internal.SHUTTER_TAPS
import dev.jordond.filmstrip.transform.internal.motionField
import dev.jordond.filmstrip.transform.internal.motionSizeOf
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.kCIFormatRGBAf
import platform.Foundation.NSData
import platform.Foundation.dataWithBytes
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.random.Random

internal class ShutterPicture(
  val width: Int,
  val height: Int,
  val rgba: FloatArray,
) {
  fun motionFrom(reference: ShutterPicture): MotionField = motionField(reference.luma(), luma())

  fun luma(): MotionLuma {
    val size = motionSizeOf(Size(width, height))
    val across = FloatArray(size.width * height)
    for (row in 0 until height) {
      for (cell in 0 until size.width) {
        across[row * size.width + cell] =
          averageOf(cell, width.toFloat() / size.width) { column ->
            val at = (row * width + column) * CHANNELS
            MotionFigures.LUMA.indices.fold(
              0f,
            ) { sum, channel -> sum + MotionFigures.LUMA[channel] * rgba[at + channel] }
          }
      }
    }
    val codes =
      FloatArray(size.width * size.height) { index ->
        MAX_CODE *
          averageOf(index / size.width, height.toFloat() / size.height) { row ->
            across[row * size.width + index % size.width]
          }
      }
    return MotionLuma(size.width, size.height, codes)
  }

  fun blurred(
    motion: MotionField,
    scale: Double,
  ): ShutterPicture {
    val out = FloatArray(rgba.size)
    for (row in 0 until height) {
      for (column in 0 until width) {
        val cellX = (column + 0.5f) / width * motion.width - 0.5f
        val cellY = (row + 0.5f) / height * motion.height - 0.5f
        val travelX = bilinear(cellX, cellY, motion.width, motion.height) { motion.x[it] } * width * scale.toFloat()
        val travelY = bilinear(cellX, cellY, motion.width, motion.height) { motion.y[it] } * height * scale.toFloat()
        val at = (row * width + column) * CHANNELS
        repeat(CHANNELS) { channel ->
          var sum = 0f
          repeat(SHUTTER_TAPS) { tap ->
            val along = tap.toFloat() / (SHUTTER_TAPS - 1) - 0.5f
            sum +=
              bilinear(column + travelX * along, row + travelY * along, width, height) {
                rgba[it * CHANNELS + channel]
              }
          }
          out[at + channel] = sum / SHUTTER_TAPS
        }
      }
    }
    return ShutterPicture(width, height, out)
  }

  fun mixedWith(
    over: ShutterPicture,
    weight: Float,
  ): ShutterPicture =
    ShutterPicture(width, height, FloatArray(rgba.size) { rgba[it] * (1f - weight) + over.rgba[it] * weight })

  fun codesFrom(other: ShutterPicture): Double {
    check(width == other.width && height == other.height) {
      "A ${width}x$height picture cannot be read against a ${other.width}x${other.height} one."
    }
    return rgba.indices.sumOf { abs(rgba[it] - other.rgba[it]).toDouble() } / rgba.size * MAX_CODE
  }

  @OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
  fun image(): CIImage {
    val data = rgba.usePinned { NSData.dataWithBytes(it.addressOf(0), (rgba.size * Float.SIZE_BYTES).toULong()) }
    return CIImage.imageWithBitmapData(
      data,
      bytesPerRow = (width * CHANNELS * Float.SIZE_BYTES).toULong(),
      size = CGSizeMake(width.toDouble(), height.toDouble()),
      format = kCIFormatRGBAf,
      colorSpace = null,
    )
  }

  companion object {
    const val CHANNELS = 4
    private const val MAX_CODE = 255f

    private fun averageOf(
      cell: Int,
      span: Float,
      at: (Int) -> Float,
    ): Float {
      val from = cell * span
      val to = from + span
      var sum = 0f
      for (index in floor(from).toInt() until ceil(to - ROUNDING).toInt()) {
        sum += (minOf(index + 1f, to) - maxOf(index.toFloat(), from)) * at(index)
      }
      return sum / span
    }

    private fun bilinear(
      x: Float,
      y: Float,
      width: Int,
      height: Int,
      at: (Int) -> Float,
    ): Float {
      val column = x.coerceIn(0f, width - 1f)
      val row = y.coerceIn(0f, height - 1f)
      val left = floor(column).toInt()
      val top = floor(row).toInt()
      val right = minOf(left + 1, width - 1)
      val bottom = minOf(top + 1, height - 1)
      val across = column - left
      val down = row - top
      val upper = at(top * width + left) * (1 - across) + at(top * width + right) * across
      val lower = at(bottom * width + left) * (1 - across) + at(bottom * width + right) * across
      return upper * (1 - down) + lower * down
    }

    private const val ROUNDING = 1e-3f
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.shutterPicture(
  width: Int,
  height: Int,
): ShutterPicture {
  val rgba = FloatArray(width * height * ShutterPicture.CHANNELS)
  rgba.usePinned { pinned ->
    CIContext().render(
      this,
      toBitmap = pinned.addressOf(0),
      rowBytes = (width * ShutterPicture.CHANNELS * Float.SIZE_BYTES).toLong(),
      bounds = CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()),
      format = kCIFormatRGBAf,
      colorSpace = null,
    )
  }
  return ShutterPicture(width, height, rgba)
}

internal class MovingTexture(
  private val cellPx: Float,
  seed: Int = 1,
) {
  private val planes =
    List(COLOURS) { colour ->
      LAYERS.map { (cells, amount) ->
        Layer(cells * cellPx, amount, Random(seed * 1_000 + colour * 100 + cells.toInt()))
      }
    }

  fun colourAt(
    x: Float,
    y: Float,
  ): List<Float> = planes.map { layers -> layers.fold(0.5f) { sum, layer -> sum + layer.at(x, y) }.coerceIn(0f, 1f) }

  fun picture(
    width: Int,
    height: Int,
    dx: Float = 0f,
    dy: Float = 0f,
  ): ShutterPicture {
    val rgba = FloatArray(width * height * ShutterPicture.CHANNELS)
    for (row in 0 until height) {
      for (column in 0 until width) {
        val at = (row * width + column) * ShutterPicture.CHANNELS
        colourAt(column - dx, row - dy).forEachIndexed { channel, code -> rgba[at + channel] = code }
        rgba[at + COLOURS] = 1f
      }
    }
    return ShutterPicture(width, height, rgba)
  }

  private class Layer(
    private val size: Float,
    private val amount: Float,
    random: Random,
  ) {
    private val grid = FloatArray(GRID * GRID) { random.nextFloat() * 2f - 1f }

    fun at(
      x: Float,
      y: Float,
    ): Float {
      val column = x / size + MARGIN
      val row = y / size + MARGIN
      val left = floor(column).toInt()
      val top = floor(row).toInt()
      val across = column - left
      val down = row - top
      val upper = node(left, top) * (1 - across) + node(left + 1, top) * across
      val lower = node(left, top + 1) * (1 - across) + node(left + 1, top + 1) * across
      return amount * (upper * (1 - down) + lower * down)
    }

    private fun node(
      column: Int,
      row: Int,
    ): Float = grid[row.mod(GRID) * GRID + column.mod(GRID)]
  }

  private companion object {
    const val COLOURS = 3
    const val GRID = 96
    const val MARGIN = 12
    val LAYERS = listOf(12f to 0.16f, 4f to 0.14f, 2.5f to 0.12f, 1.2f to 0.1f)
  }
}

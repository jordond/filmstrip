package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.MotionField
import dev.jordond.filmstrip.transform.internal.MotionFigures
import dev.jordond.filmstrip.transform.internal.MotionLuma
import dev.jordond.filmstrip.transform.internal.SHUTTER_TAPS
import dev.jordond.filmstrip.transform.internal.motionField
import dev.jordond.filmstrip.transform.internal.motionSizeOf
import kotlin.math.abs
import kotlin.math.floor

internal fun smearedAs(
  before: ReadPicture,
  sharp: ReadPicture,
  scale: Double,
): DoubleArray {
  val field = motionField(lumaOf(before), lumaOf(sharp))
  val (width, height) = sharp.width to sharp.height
  return DoubleArray(width * height) { index ->
    val across = (index % width + 0.5) / width
    val down = (index / width + 0.5) / height
    val dx = field.read(field.x, across, down) * scale
    val dy = field.read(field.y, across, down) * scale
    (0 until SHUTTER_TAPS).sumOf { tap ->
      val along = tap / (SHUTTER_TAPS - 1.0) - 0.5
      bilinear(width, height, (across + dx * along) * width - 0.5, (down + dy * along) * height - 0.5) {
        sharp.codeAt(it, SMEAR_CHANNEL).toDouble()
      }
    } / SHUTTER_TAPS
  }
}

private fun MotionField.read(
  plane: FloatArray,
  across: Double,
  down: Double,
): Double = bilinear(width, height, across * width - 0.5, down * height - 0.5) { plane[it].toDouble() }

private fun bilinear(
  width: Int,
  height: Int,
  x: Double,
  y: Double,
  at: (Int) -> Double,
): Double {
  val column = x.coerceIn(0.0, width - 1.0)
  val row = y.coerceIn(0.0, height - 1.0)
  val left = floor(column).toInt()
  val top = floor(row).toInt()
  val right = minOf(left + 1, width - 1)
  val bottom = minOf(top + 1, height - 1)
  val upper = at(top * width + left) * (1 - (column - left)) + at(top * width + right) * (column - left)
  val lower = at(bottom * width + left) * (1 - (column - left)) + at(bottom * width + right) * (column - left)
  return upper * (1 - (row - top)) + lower * (row - top)
}

private fun lumaOf(picture: ReadPicture): MotionLuma {
  val grid = motionSizeOf(Size(picture.width, picture.height))
  val cell = picture.width / grid.width
  val codes =
    FloatArray(grid.width * grid.height) { index ->
      var sum = 0f
      for (y in index / grid.width * cell until (index / grid.width + 1) * cell) {
        for (x in index % grid.width * cell until (index % grid.width + 1) * cell) {
          MotionFigures.LUMA.forEachIndexed { channel, weight ->
            sum += weight * picture.codeAt(y * picture.width + x, channel)
          }
        }
      }
      sum / (cell * cell)
    }
  return MotionLuma(grid.width, grid.height, codes)
}

internal fun ReadPicture.differenceFrom(expected: DoubleArray): Double =
  expected.indices.sumOf { abs(codeAt(it, SMEAR_CHANNEL) - expected[it]) } / expected.size

internal fun ReadPicture.differenceFrom(other: ReadPicture): Double =
  differenceFrom(DoubleArray(other.width * other.height) { other.codeAt(it, SMEAR_CHANNEL).toDouble() })

private const val SMEAR_CHANNEL = 1

package dev.jordond.filmstrip.picture.heif

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.MalformedPicture
import kotlin.math.abs

internal class ClapCrop(
  val left: Int,
  val top: Int,
  val right: Int,
  val bottom: Int,
  val clamped: Boolean,
)

internal fun ByteView.clapCrop(
  clap: Box,
  frame: Size,
): ClapCrop? {
  val fields = clapFields(clap) ?: return null
  if (frame.width <= 0 || frame.height <= 0) return null
  val width = narrow(fields[0], fields[1])
  val height = narrow(fields[2], fields[3])
  val horizontal = narrow(fields[4].toInt().toLong(), fields[5])
  val vertical = narrow(fields[6].toInt().toLong(), fields[7])
  val leftEdge = horizontal + narrow(frame.width - 1L, 2) - (width - 1) / 2
  val topEdge = vertical + narrow(frame.height - 1L, 2) - (height - 1) / 2
  val left = leftEdge.roundedDown()
  val top = topEdge.rounded()
  val right = (width - 1 + left).rounded()
  val bottom = (height - 1 + top).rounded()
  val kept =
    ClapCrop(
      left = maxOf(left, 0),
      top = maxOf(top, 0),
      right = minOf(right, frame.width - 1),
      bottom = minOf(bottom, frame.height - 1),
      clamped = left < 0 || top < 0 || right >= frame.width || bottom >= frame.height,
    )
  return kept.takeIf { it.left <= it.right && it.top <= it.bottom }
}

internal fun PictureCrop.narrowedTo(
  crop: ClapCrop,
  orientation: PictureOrientation,
  shown: Size,
): PictureCrop {
  val first = orientation.sourceOf(crop.left, crop.top, shown)
  val last = orientation.sourceOf(crop.right, crop.bottom, shown)
  return PictureCrop(
    left = left + minOf(first.x, last.x),
    top = top + minOf(first.y, last.y),
    size = Size(abs(last.x - first.x) + 1, abs(last.y - first.y) + 1),
  )
}

private fun ByteView.clapFields(clap: Box): LongArray? {
  val box = within(clap.end)
  val fields = LongArray(CLAP_FIELDS) { box.u32(clap.start + it * 4) }
  if ((0 until CLAP_FIELDS step 2).any { fields[it + 1] == 0L }) return null
  if (CLAP_UNSIGNED_FIELDS.any { fields[it] > Int.MAX_VALUE }) return null
  return fields
}

private class HeifFraction(
  val numerator: Long,
  val denominator: Long,
) {
  operator fun plus(other: HeifFraction): HeifFraction =
    if (denominator == other.denominator) {
      wide(numerator + other.numerator, denominator)
    } else {
      wide(numerator * other.denominator + other.numerator * denominator, denominator * other.denominator)
    }

  operator fun minus(other: HeifFraction): HeifFraction =
    if (denominator == other.denominator) {
      wide(numerator - other.numerator, denominator)
    } else {
      wide(numerator * other.denominator - other.numerator * denominator, denominator * other.denominator)
    }

  operator fun plus(value: Int): HeifFraction = wide(numerator + value * denominator, denominator)

  operator fun minus(value: Int): HeifFraction = wide(numerator - value * denominator, denominator)

  operator fun div(value: Int): HeifFraction = wide(numerator, denominator * value)

  fun roundedDown(): Int = (numerator / denominator).toInt()

  fun rounded(): Int = ((numerator + denominator / 2) / denominator).toInt()
}

private fun narrow(
  numerator: Long,
  denominator: Long,
): HeifFraction {
  var n = numerator
  var d = denominator
  while (d > FRACTION_RANGE || d < -FRACTION_RANGE) {
    n /= 2
    d /= 2
  }
  while (d > 1 && (n > FRACTION_RANGE || n < -FRACTION_RANGE)) {
    n /= 2
    d /= 2
  }
  return HeifFraction(n, d)
}

private fun wide(
  numerator: Long,
  denominator: Long,
): HeifFraction {
  var n = numerator
  var d = denominator
  while (n < Int.MIN_VALUE || n > Int.MAX_VALUE || d < Int.MIN_VALUE || d > Int.MAX_VALUE) {
    n = (n + if (n >= 0) 1 else -1) / 2
    d = (d + if (d >= 0) 1 else -1) / 2
  }
  return HeifFraction(n, d)
}

private const val CLAP_FIELDS = 8
private val CLAP_UNSIGNED_FIELDS = intArrayOf(0, 1, 2, 3, 5, 7)

private const val FRACTION_RANGE = 0x10000

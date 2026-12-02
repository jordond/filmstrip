package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.picturePeakBytes

internal fun pictureTooLargeToRead(
  image: ImageSource,
  ceiling: Long = PICTURE_PEAK_CEILING,
): String =
  "The overlay image ${image.describe()} is too large to read. Its encoded bytes must fit in $ceiling bytes, the " +
    "most one picture may hold."

internal const val TEXT_TEXEL_BYTES: Int = 4 * Short.SIZE_BYTES

internal const val FLOAT_TEXEL_BYTES: Long = 16L

internal fun textRasterFits(
  width: Long,
  height: Long,
  bytesPerTexel: Int,
  band: Long?,
  ceiling: Long = PICTURE_PEAK_CEILING,
): Boolean {
  require(bytesPerTexel > 0) { "a texel takes at least one byte, not $bytesPerTexel" }
  if (width < 0 || height < 0 || width > Int.MAX_VALUE || height > Int.MAX_VALUE) return false
  if (width == 0L || height == 0L) return true
  val texels = width * height
  if (texels > Long.MAX_VALUE / maxOf(bytesPerTexel.toLong(), FLOAT_TEXEL_BYTES)) return false
  val peak = picturePeakBytes(held = texels * bytesPerTexel, band = band, made = texels * FLOAT_TEXEL_BYTES)
  return peak != null && peak <= ceiling
}

internal fun textTooLargeToDraw(
  width: Long,
  height: Long,
  bytesPerTexel: Int,
  ceiling: Long = PICTURE_PEAK_CEILING,
): String =
  "The $width by $height text is too large to draw. Its raster at $bytesPerTexel bytes a texel, the floats an HDR " +
    "frame draws it from at $FLOAT_TEXEL_BYTES bytes a texel and any copies held on the way must fit in $ceiling bytes."

internal fun textAllocationFailed(
  width: Int,
  height: Int,
): String = "The $width by $height text could not be drawn, since this device could not allocate its raster."

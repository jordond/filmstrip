package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.picturePeakBytes
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.plus
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGColorSpaceRef
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.kCIFormatRGBAf
import platform.Foundation.NSData
import platform.Foundation.dataWithBytesNoCopy
import platform.posix.free
import platform.posix.malloc
import platform.posix.memcpy
import kotlin.math.roundToInt

@OptIn(ExperimentalForeignApi::class)
internal class StoredBands(
  private val image: CIImage,
  private val size: Size,
  private val reader: CIContext,
  bandTexels: Int = BAND_TEXELS,
) {
  val rows: Int = bandRows(size, bandTexels)

  private val floats = FloatArray(rows * size.width * RGBA)
  private val left = image.extent.useContents { origin.x }
  private val top = image.extent.useContents { origin.y + size.height }

  fun forEach(band: (row: Int, samples: ShortArray) -> Unit) {
    var row = 0
    while (row < size.height) {
      val samples = read(row)
      band(row, samples)
      row += samples.size / (size.width * RGBA)
    }
  }

  fun read(row: Int): ShortArray {
    val count = minOf(rows, size.height - row)
    floats.usePinned { pinned ->
      reader.render(
        image = image,
        toBitmap = pinned.addressOf(0),
        rowBytes = (size.width * RGBA * Float.SIZE_BYTES).toLong(),
        bounds = CGRectMake(left, top - row - count, size.width.toDouble(), count.toDouble()),
        format = kCIFormatRGBAf,
        colorSpace = null,
      )
    }
    val samples = ShortArray(count * size.width * RGBA)
    floats.straightInto(samples, 0, samples.size)
    return samples
  }
}

@OptIn(ExperimentalForeignApi::class)
internal class PremultipliedFloats(
  private val size: Size,
  ceiling: Long,
) {
  private val bytes = size.width.toLong() * size.height * RGBA * Float.SIZE_BYTES
  private val floats: CPointer<FloatVar> =
    malloc(bytes.convert())?.reinterpret()
      ?: throw PictureTooLargeToDraw(tooLargeToDraw(size.width.toLong(), size.height.toLong(), ceiling))

  fun write(
    row: Int,
    band: FloatArray,
    count: Int = band.size,
  ) {
    if (count == 0) return
    band.usePinned { memcpy(floats + row.toLong() * size.width * RGBA, it.addressOf(0), count.toULong() * 4u) }
  }

  @OptIn(BetaInteropApi::class)
  fun image(colorSpace: CGColorSpaceRef?): CIImage =
    CIImage.imageWithBitmapData(
      data = NSData.dataWithBytesNoCopy(floats, bytes.toULong(), freeWhenDone = true),
      bytesPerRow = (size.width * RGBA * Float.SIZE_BYTES).toULong(),
      size = CGSizeMake(size.width.toDouble(), size.height.toDouble()),
      format = kCIFormatRGBAf,
      colorSpace = colorSpace,
    )

  fun release() = free(floats)
}

internal fun drawnPeakBytes(
  width: Long,
  height: Long,
  held: Long?,
  bandTexels: Int = BAND_TEXELS,
): Long? {
  if (width <= 0 || height <= 0) return picturePeakBytes(held, 0L, 0L)
  val band = drawnBandBytes(width, height, bandTexels) ?: return null
  if (width > Long.MAX_VALUE / FLOAT_TEXEL_BYTES / height) return null
  return picturePeakBytes(held = held, band = band, made = width * height * FLOAT_TEXEL_BYTES)
}

internal fun drawnBandBytes(
  width: Long,
  height: Long,
  bandTexels: Int = BAND_TEXELS,
): Long? {
  if (width <= 0 || height <= 0) return 0L
  if (width > Int.MAX_VALUE / RGBA || height > Int.MAX_VALUE) return null
  return bandRows(Size(width.toInt(), height.toInt()), bandTexels) * width * BAND_TEXEL_BYTES
}

internal class PictureTooLargeToDraw(
  reason: String,
) : IllegalStateException(reason)

internal fun tooLargeToDraw(
  width: Long,
  height: Long,
  ceiling: Long,
): String =
  "The $width by $height picture is too large to draw at its color. Its premultiplied floats, sixteen bytes a " +
    "texel, the band of samples they are made from and the decode they are read out of must fit in $ceiling bytes " +
    "and in the memory this process can allocate."

internal fun FloatArray.straightInto(
  samples: ShortArray,
  offset: Int,
  count: Int,
) {
  for (texel in 0 until count step RGBA) {
    val alpha = this[texel + ALPHA]
    repeat(RGBA) { channel ->
      val value =
        when {
          channel == ALPHA -> alpha
          alpha > 0f -> this[texel + channel] / alpha
          else -> 0f
        }
      val held = if (value > 0f) minOf(value, 1f) else 0f
      samples[offset + texel + channel] = (held * TOP_SAMPLE).roundToInt().toShort()
    }
  }
}

private fun bandRows(
  size: Size,
  bandTexels: Int,
): Int = (bandTexels / size.width).coerceIn(1, size.height)

private const val RGBA = 4
private const val ALPHA = 3

private const val BAND_TEXEL_BYTES = 48L

internal const val BAND_TEXELS: Int = 1 shl 20

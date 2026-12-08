package dev.jordond.filmstrip.effects.overlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.pictureCropOf
import dev.jordond.filmstrip.picture.pictureFrameOf
import dev.jordond.filmstrip.picture.picturePeakBytes
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The largest picture [decodeStillBitmap] hands back, so a bigger one is decoded at a lower resolution.
 *
 * @property maxSide The most pixels the decoded picture has on a side.
 * @property maxTexels The most pixels the decoded picture has in all.
 */
@InternalFilmstripApi
public class StillTarget(
  public val maxSide: Int,
  public val maxTexels: Long,
)

/**
 * What [decodeStillBitmap] makes of the bytes of a still image.
 */
@InternalFilmstripApi
public sealed interface StillBitmap {
  /**
   * A picture turned upright and converted to sRGB codes.
   *
   * @property bitmap A straight alpha bitmap, owned by the caller.
   * @property scaledFrom The size the picture shows at when it is decoded whole, or null when the bitmap is that size.
   * @property limits What this device's decoder could not keep of the picture.
   */
  @InternalFilmstripApi
  public class Upright(
    public val bitmap: Bitmap,
    public val scaledFrom: Size?,
    public val limits: List<Degradation>,
  ) : StillBitmap

  /**
   * A picture that cannot be drawn.
   *
   * @property message The reason, as a sentence.
   */
  @InternalFilmstripApi
  public class Refused(
    public val message: String,
  ) : StillBitmap
}

/**
 * Decodes the [bytes] of a still image the way an overlay picture is decoded.
 *
 * The decode applies the whole EXIF or HEIF orientation, including a mirror, and converts a tagged picture to sRGB
 * codes, so the bitmap shows the picture as it is meant to be seen. An animated picture gives its first frame.
 *
 * The size the decoder holds in memory is the size the container records, ahead of any crop, or the decoder's own
 * bounds when the container cannot be read. A picture whose decode would hold more than the shared peak ceiling is
 * refused by name before anything is decoded, as is one whose size neither can read. Otherwise it is decoded at the
 * largest power of two reduction that keeps the picture at least as large as it is when scaled to fit [target], cut
 * to its crop, and resampled once to exactly that size once its orientation and color are applied.
 */
@InternalFilmstripApi
public fun decodeStillBitmap(
  bytes: ByteArray,
  target: StillTarget? = null,
): StillBitmap = decodeStillBitmap(bytes, target, ::decoderBounds)

internal fun decodeStillBitmap(
  bytes: ByteArray,
  target: StillTarget?,
  boundsOf: (ByteArray) -> Size?,
): StillBitmap {
  val extent = pictureFrameOf(bytes) ?: boundsOf(bytes) ?: return StillBitmap.Refused(STILL_SIZE_UNREAD)
  stillPeakRefusal(extent)?.let { return StillBitmap.Refused(it) }
  val crop = pictureCropOf(bytes)
  val kept = crop?.size ?: extent
  val sampling = target?.let { stillSampling(kept, it, crop) }
  return try {
    when (val read = EncodedPicture.Read(bytes).read(sampling?.sample ?: 1)) {
      is DecodedPicture -> {
        try {
          val raster = read.bitmap.rasterFor(null, read.color, read.orientation, read.crop)
          val wanted = sampling?.let { read.orientation.orientedSize(it.target) }
          val upright = raster.bitmap.downTo(wanted)
          val drawn = Size(upright.width, upright.height)
          StillBitmap.Upright(
            upright,
            stillScaledFrom(read.orientation.orientedSize(kept), drawn),
            read.limits.map { it.cause },
          )
        } finally {
          read.bitmap.recycle()
        }
      }
      is RefusedPicture -> {
        StillBitmap.Refused(read.reason)
      }
      UnreadablePicture, ContextlessPicture -> {
        StillBitmap.Refused("The still image could not be decoded.")
      }
    }
  } catch (_: OutOfMemoryError) {
    StillBitmap.Refused(stillAllocationFailed(extent))
  }
}

internal fun stillScaledFrom(
  full: Size,
  drawn: Size,
): Size? = full.takeIf { it != drawn }

private fun decoderBounds(bytes: ByteArray): Size? {
  val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
  return if (options.outWidth > 0 && options.outHeight > 0) Size(options.outWidth, options.outHeight) else null
}

/**
 * How [decodeStillBitmap] reads a still of a given size.
 *
 * @property sample The power of two the decoder reduces the picture by.
 * @property target The size the picture is resampled to once it is cut to its crop, ahead of its orientation.
 */
@Poko
@InternalFilmstripApi
public class StillSampling(
  public val sample: Int,
  public val target: Size,
)

/**
 * The [StillSampling] of a picture whose crop is [kept] texels in size, so it lands inside [target].
 *
 * The reduction is the largest power of two that leaves the picture at least as large as the size it lands on. When the
 * decoder is cut to a [crop] the reduction also divides every edge of the crop, so the cut keeps whole texels.
 */
@InternalFilmstripApi
public fun stillSampling(
  kept: Size,
  target: StillTarget,
  crop: PictureCrop? = null,
): StillSampling {
  val landed = stillTargetSize(kept, target)
  var sample = 1
  while (sample < MAX_SAMPLE_SIZE && kept.reducedBy(sample * 2).covers(landed) && crop.dividesBy(sample * 2)) {
    sample *= 2
  }
  return StillSampling(sample, landed)
}

private fun PictureCrop?.dividesBy(sample: Int): Boolean = this == null || sampledBy(sample) != null

private fun Bitmap.downTo(wanted: Size?): Bitmap {
  val shown = Size(width, height)
  if (wanted == null || wanted == shown || !shown.covers(wanted)) return this
  val pixels = IntArray(width * height)
  getPixels(pixels, 0, width, 0, 0, width, height)
  recycle()
  return straightBitmap(wanted, resampleStraight(pixels, shown, wanted))
}

/**
 * The size a picture of [stored] texels lands on once it is held to [target].
 */
@InternalFilmstripApi
public fun stillTargetSize(
  stored: Size,
  target: StillTarget,
): Size {
  var width = stored.width.toLong()
  var height = stored.height.toLong()
  val longest = max(width, height)
  if (longest > target.maxSide) {
    width = max(width * target.maxSide / longest, 1)
    height = max(height * target.maxSide / longest, 1)
  }
  if (width * height > target.maxTexels) {
    val factor = sqrt(target.maxTexels.toDouble() / (width * height))
    width = max((width * factor).toLong(), 1)
    height = max((height * factor).toLong(), 1)
    while (width * height > target.maxTexels && max(width, height) > 1) {
      if (width >= height) width-- else height--
    }
  }
  return Size(width.toInt(), height.toInt())
}

private fun Size.reducedBy(sample: Int): Size = Size(max(width / sample, 1), max(height / sample, 1))

private fun Size.covers(other: Size): Boolean = width >= other.width && height >= other.height

internal fun stillPeakBytes(stored: Size): Long? {
  val texels = stored.width.toLong() * stored.height
  return picturePeakBytes(
    held = texels * STILL_BITMAP_BYTES,
    band = texels * STILL_ARRAY_BYTES,
    made =
      texels * STILL_BITMAP_BYTES,
  )
}

internal fun stillPeakRefusal(
  stored: Size,
  ceiling: Long = PICTURE_PEAK_CEILING,
): String? {
  val peak = stillPeakBytes(stored)
  if (peak != null && peak <= ceiling) return null
  return "The ${stored.width} by ${stored.height} still image is too large to decode. The bitmap, the three arrays " +
    "its orientation and color are applied through and the bitmap made from them must fit in $ceiling bytes, the " +
    "most one picture may hold."
}

internal fun stillAllocationFailed(stored: Size): String =
  "The ${stored.width} by ${stored.height} still image could not be decoded, since this device could not allocate " +
    "the memory it needs."

private const val STILL_SIZE_UNREAD =
  "The still image could not be decoded, since neither its container nor the decoder could read its size."

private const val MAX_SAMPLE_SIZE = 1 shl 16
private const val STILL_BITMAP_BYTES = 4L
private const val STILL_ARRAY_BYTES = 3 * STILL_BITMAP_BYTES

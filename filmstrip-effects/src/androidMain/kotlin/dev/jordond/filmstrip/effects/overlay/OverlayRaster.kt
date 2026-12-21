package dev.jordond.filmstrip.effects.overlay

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.util.Half
import androidx.core.graphics.createBitmap
import androidx.media3.common.OverlaySettings
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.PictureColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.linearToSrgb
import dev.jordond.filmstrip.color.pictureLight
import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.effects.media3WorkingLight
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.croppedSamples
import dev.jordond.filmstrip.picture.orientedSamples
import java.nio.ShortBuffer
import kotlin.math.max
import kotlin.math.roundToInt

internal fun textBandBytes(
  width: Long,
  height: Long,
): Long? {
  if (width <= 0 || height <= 0) return 0L
  val perTexel = (WORKING_TEXEL_BYTES + CODE_TEXEL_BYTES).toLong()
  return if (width > Long.MAX_VALUE / perTexel / height) null else width * height * perTexel
}

internal fun TextSamples.rasterFor(
  transfer: HdrTransfer?,
  rasterOf: (samples: ShortArray, size: Size, transfer: HdrTransfer?, color: PictureColor?) -> Raster = ::rasterOf,
): TextRaster.Made<Raster> =
  try {
    TextRaster.Drawn(rasterOf(samples, size, transfer, null))
  } catch (_: OutOfMemoryError) {
    TextRaster.Refused(textAllocationFailed(size.width, size.height))
  }

internal class Raster(
  val bitmap: Bitmap,
  val hdrLuminance: Float,
)

internal fun Bitmap.rasterFor(
  transfer: HdrTransfer?,
  color: PictureColor? = null,
  orientation: PictureOrientation = PictureOrientation.Normal,
  crop: PictureCrop? = null,
): Raster {
  val stored = size()
  val kept = crop?.size ?: stored
  val shown = orientation.orientedSize(kept)
  val wide = wideSamples()
  if (wide != null) {
    val cut = crop?.let { croppedSamples(it, wide, stored) } ?: wide
    return rasterOf(orientedSamples(orientation, cut, kept), shown, transfer, color)
  }
  val pixels = IntArray(width * height)
  getPixels(pixels, 0, width, 0, 0, width, height)
  val cut = crop?.let { croppedSamples(it, pixels, stored) } ?: pixels
  val oriented = orientedSamples(orientation, cut, kept)
  if (transfer == null) return sdrRaster(shown, pictureSrgbCodes(color, oriented))
  val texels = media3HdrTexels(oriented, transfer, color)
  return Raster(straightBitmap(shown, texels.argb), texels.hdrLuminance)
}

internal fun rasterOf(
  samples: ShortArray,
  size: Size,
  transfer: HdrTransfer?,
  color: PictureColor?,
): Raster {
  if (transfer == null) return sdrRaster(size, pictureSrgbCodes(color, samples))
  val texels = media3HdrTexels(pictureLight(color, samples), transfer)
  return Raster(straightBitmap(size, texels.argb), texels.hdrLuminance)
}

private fun sdrRaster(
  size: Size,
  argb: IntArray,
): Raster = Raster(straightBitmap(size, argb), OverlaySettings.DEFAULT_HDR_LUMINANCE_MULTIPLIER)

internal fun straightBitmap(
  size: Size,
  argb: IntArray,
): Bitmap {
  val copy = createBitmap(size.width, size.height)
  var filled = false
  try {
    copy.isPremultiplied = false
    copy.setPixels(argb, 0, size.width, 0, 0, size.width, size.height)
    filled = true
  } finally {
    if (!filled) copy.recycle()
  }
  return copy
}

internal fun Bitmap.wideSamples(): ShortArray? {
  val curve = halfFloatCurve() ?: return null
  check(curve != HalfFloatCurve.Unknown) { "A half float bitmap in $colorSpace has no sRGB samples to read." }
  val halves = ShortArray(width * height * RGBA)
  copyPixelsToBuffer(ShortBuffer.wrap(halves))
  return ShortArray(halves.size) {
    val sample = Half.toFloat(halves[it]).coerceIn(0f, 1f)
    val encoded = if (curve == HalfFloatCurve.Linear && it % RGBA != ALPHA) linearToSrgb(sample) else sample
    (encoded * TOP_SAMPLE).roundToInt().toShort()
  }
}

internal enum class HalfFloatCurve {
  Srgb,

  Linear,

  Unknown,
}

internal fun Bitmap.halfFloatCurve(): HalfFloatCurve? {
  if (config != Bitmap.Config.RGBA_F16) return null
  return when (colorSpace) {
    ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB) -> HalfFloatCurve.Srgb
    ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB) -> HalfFloatCurve.Linear
    else -> HalfFloatCurve.Unknown
  }
}

/**
 * Overlay texels rewritten so media3's HDR overlay path lands each one on the light [pictureLight] gives its color.
 *
 * media3 1.11.1 draws a text overlay onto an HDR frame as its HDR luminance multiplier times the sRGB decode of each
 * texel, with no change of primaries, then blends that with the frame by the texel's alpha. Each color here is
 * [media3WorkingLight] of that light, divided by [hdrLuminance] and encoded back to sRGB, so media3's own read of it
 * undoes the mapping.
 *
 * @property argb Straight ARGB texels, each alpha as it came in.
 * @property hdrLuminance The multiplier the texels are written against, never below the level reference white reaches,
 * and raised to the brightest channel when a color goes past it.
 */
@InternalFilmstripApi
public class Media3HdrTexels(
  public val argb: IntArray,
  public val hdrLuminance: Float,
)

/**
 * Maps straight ARGB [argb] texels onto the codes media3 reads back as their light on a frame of [transfer].
 *
 * The light is what [pictureLight] gives each texel under [color], so an untagged texel lands on its authored light.
 * Reference white lands on the top code, so on a PQ frame an untagged neutral texel keeps its own code and only a
 * saturated one moves, by the change of primaries. On an HLG frame a saturated color can hold more scene light in one
 * channel than white does, and the multiplier rises to fit it rather than clip it.
 *
 * @param color How the texels describe their color, or null when they are authored sRGB.
 */
@InternalFilmstripApi
public fun media3HdrTexels(
  argb: IntArray,
  transfer: HdrTransfer,
  color: PictureColor? = null,
): Media3HdrTexels = media3HdrTexels(pictureLight(color, argb), transfer)

private fun media3HdrTexels(
  light: FloatArray,
  transfer: HdrTransfer,
): Media3HdrTexels {
  val count = light.size / RGBA
  val working = FloatArray(count * RGB)
  val nits = FloatArray(RGB)
  var hdrLuminance = media3WorkingLight(authoredHdrNits(WHITE), transfer).max()

  for (index in 0 until count) {
    for (channel in 0 until RGB) nits[channel] = light[index * RGBA + channel]
    val texel = media3WorkingLight(nits, transfer)
    for (channel in 0 until RGB) {
      working[index * RGB + channel] = texel[channel]
      hdrLuminance = max(hdrLuminance, texel[channel])
    }
  }

  val codes =
    IntArray(count) { index ->
      var color = (light[index * RGBA + RGB] * TOP_CODE).roundToInt() shl ALPHA_SHIFT
      for (channel in 0 until RGB) {
        val code = (linearToSrgb(working[index * RGB + channel] / hdrLuminance) * TOP_CODE).roundToInt()
        color = color or (code shl CHANNEL_SHIFTS[channel])
      }
      color
    }
  return Media3HdrTexels(codes, hdrLuminance)
}

internal fun Bitmap.size(): Size = Size(width, height)

private val WHITE = ArgbColor(0xFFFFFFFF)
private const val ALPHA_SHIFT = 24
private const val RGB = 3
private const val RGBA = 4
private const val ALPHA = 3
private val CHANNEL_SHIFTS = intArrayOf(16, 8, 0)

private const val WORKING_TEXEL_BYTES = RGB * Float.SIZE_BYTES
private const val CODE_TEXEL_BYTES = Int.SIZE_BYTES

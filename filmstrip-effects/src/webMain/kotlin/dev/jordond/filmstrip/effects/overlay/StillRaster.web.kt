@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.color.PictureColor
import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.effect.OverlaySource
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageBitmap
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.pictureCropOf
import dev.jordond.filmstrip.picture.pictureStoredSizeOf
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.roundToInt

/**
 * What the browser draws for a still image clip, as [stillRaster] reads it.
 */
@InternalFilmstripApi
public sealed interface StillRaster {
  /**
   * A picture ready to upload, still stored the way the file lays it out.
   *
   * @property pixels The decoded picture.
   * @property size The size of the picture as it is stored.
   * @property orientation The turn and mirror that still has to be applied to show the picture upright.
   * @property limits Each way the decode fell short of what the file stores.
   */
  @InternalFilmstripApi
  public class Drawn(
    public val pixels: StillPixels,
    public val size: Size,
    public val orientation: PictureOrientation = PictureOrientation.Normal,
    public val limits: List<Degradation> = emptyList(),
  ) : StillRaster {
    /**
     * Frees what the decode holds in the browser.
     */
    public fun release() {
      (pixels as? StillPixels.Bitmap)?.image?.close()
    }
  }

  /**
   * A picture that cannot be drawn.
   *
   * @property message The reason, as a sentence.
   */
  @InternalFilmstripApi
  public class Refused(
    public val message: String,
  ) : StillRaster
}

/**
 * The pixels of a decoded still.
 */
@InternalFilmstripApi
public sealed interface StillPixels {
  /**
   * Straight alpha RGBA codes in sRGB, four a texel in rows.
   *
   * @property rgba The codes.
   */
  @InternalFilmstripApi
  public class Codes(
    public val rgba: ByteArray,
  ) : StillPixels

  /**
   * A browser bitmap in sRGB codes, straight alpha, drawn without a read back.
   *
   * @property image The bitmap, owned by the [StillRaster.Drawn] that holds it.
   */
  @InternalFilmstripApi
  public class Bitmap(
    public val image: ImageBitmap,
  ) : StillPixels
}

/**
 * Reads [image] for a still clip, with the same decode and colour rules an overlay picture follows.
 *
 * An animated picture gives its first frame. A picture taller or wider than [maxSide] is decoded at a size that
 * fits and reports a `ResolutionClamped` limit.
 *
 * @param maxSide The largest side, in pixels, a texture on this page reaches.
 */
@InternalFilmstripApi
public suspend fun stillRaster(
  image: ImageSource,
  maxSide: Int,
): StillRaster =
  when (val decoded = decode(image, PICTURE_PEAK_CEILING, PICTURE_FETCH_TIMEOUT, maxSide)) {
    is OverlayDecode.Refused -> StillRaster.Refused(decoded.message)
    OverlayDecode.Undecodable -> StillRaster.Refused("${image.named()} could not be decoded in this browser.")
    is OverlayDecode.Animated -> firstCellOf(decoded.atlas, maxSide)
    is OverlayDecode.Decoded -> drawnOf(decoded.picture, maxSide)
  }

internal class TextureFit(
  val size: Size,
  val limit: Degradation,
)

internal fun textureFitOf(
  bytes: ByteArray,
  maxSide: Int,
): TextureFit? {
  if (pictureCropOf(bytes) != null) return null
  val stored = pictureStoredSizeOf(bytes) ?: return null
  val longest = maxOf(stored.width, stored.height)
  if (longest <= maxSide) return null
  val scale = maxSide.toDouble() / longest
  val fitted =
    Size((stored.width * scale).roundToInt().coerceAtLeast(1), (stored.height * scale).roundToInt().coerceAtLeast(1))
  return TextureFit(fitted, textureClamp(stored, fitted, maxSide))
}

internal fun textureClamp(
  stored: Size,
  fitted: Size,
  maxSide: Int,
): Degradation =
  Degradation(
    DegradationReason.ResolutionClamped,
    "The picture is ${stored.width} by ${stored.height} pixels, past the $maxSide this page's textures reach on a " +
      "side, so it is decoded at ${fitted.width} by ${fitted.height}.",
  )

private fun firstCellOf(
  atlas: AnimatedAtlas,
  maxSide: Int,
): StillRaster {
  val cell = atlas.grid.cells.first()
  val width = atlas.grid.size.width
  val out = ByteArray(cell.size.width * cell.size.height * TEXEL_BYTES)
  val row = cell.size.width * TEXEL_BYTES
  for (y in 0 until cell.size.height) {
    atlas.codes.copyInto(
      out,
      y * row,
      ((cell.top + y) * width + cell.left) * TEXEL_BYTES,
      ((cell.top + y) * width + cell.left) * TEXEL_BYTES + row,
    )
  }
  return shown(out.packed(), cell.size, atlas.color, PictureOrientation.Normal, maxSide, emptyList())
}

private suspend fun drawnOf(
  picture: OverlayPicture,
  maxSide: Int,
): StillRaster {
  val orientation = picture.orientation
  val argb =
    when (val source = picture.source) {
      is OverlaySource.Samples -> {
        return shown(
          pictureSrgbCodes(picture.color, source.samples),
          picture.size,
          null,
          orientation,
          maxSide,
          picture.limits,
        )
      }
      is OverlaySource.Codes -> {
        source.codes.packed()
      }
      is OverlaySource.Image -> {
        val bitmap = source.image.unsafeCast<ImageBitmap>()
        if (picture.color == null) return held(bitmap, picture.size, orientation, maxSide, picture.limits)
        val codes = codesOf(bitmap)
        bitmap.close()
        (codes ?: return StillRaster.Refused("The picture could not be read back from the browser's decoder.")).packed()
      }
    }
  return shown(argb, picture.size, picture.color, orientation, maxSide, picture.limits)
}

private fun held(
  bitmap: ImageBitmap,
  stored: Size,
  orientation: PictureOrientation,
  maxSide: Int,
  limits: List<Degradation>,
): StillRaster {
  val refusal = tooWide(orientation.orientedSize(stored), maxSide)
  if (refusal != null) {
    bitmap.close()
    return refusal
  }
  return StillRaster.Drawn(StillPixels.Bitmap(bitmap), stored, orientation, limits)
}

private fun shown(
  argb: IntArray,
  stored: Size,
  color: PictureColor?,
  orientation: PictureOrientation,
  maxSide: Int,
  limits: List<Degradation>,
): StillRaster {
  tooWide(orientation.orientedSize(stored), maxSide)?.let { return it }
  val srgb = if (color == null) argb else pictureSrgbCodes(color, argb)
  return StillRaster.Drawn(StillPixels.Codes(srgb.straightRgba()), stored, orientation, limits)
}

private fun tooWide(
  size: Size,
  maxSide: Int,
): StillRaster.Refused? =
  if (maxOf(size.width, size.height) > maxSide) {
    StillRaster.Refused(
      "The picture is ${size.width} by ${size.height} pixels, past the $maxSide this page's textures reach on a side.",
    )
  } else {
    null
  }

private fun ByteArray.packed(): IntArray =
  IntArray(size / TEXEL_BYTES) { texel ->
    val at = texel * TEXEL_BYTES
    ((this[at + ALPHA].toInt() and BYTE_MASK) shl ALPHA_SHIFT) or
      ((this[at].toInt() and BYTE_MASK) shl RED_SHIFT) or
      ((this[at + 1].toInt() and BYTE_MASK) shl GREEN_SHIFT) or
      (this[at + 2].toInt() and BYTE_MASK)
  }

private fun IntArray.straightRgba(): ByteArray {
  val out = ByteArray(size * TEXEL_BYTES)
  for (texel in indices) {
    val packed = this[texel]
    val at = texel * TEXEL_BYTES
    out[at] = (packed shr RED_SHIFT).toByte()
    out[at + 1] = (packed shr GREEN_SHIFT).toByte()
    out[at + 2] = packed.toByte()
    out[at + ALPHA] = (packed ushr ALPHA_SHIFT).toByte()
  }
  return out
}

private const val TEXEL_BYTES = 4
private const val ALPHA = 3
private const val BYTE_MASK = 0xFF
private const val ALPHA_SHIFT = 24
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8

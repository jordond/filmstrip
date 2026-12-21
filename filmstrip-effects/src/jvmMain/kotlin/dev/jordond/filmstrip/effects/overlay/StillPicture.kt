package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.animated.AnimatedPicture
import dev.jordond.filmstrip.picture.animated.AnimatedRead
import dev.jordond.filmstrip.picture.animated.CompositeResult
import dev.jordond.filmstrip.picture.animated.FramePixels
import dev.jordond.filmstrip.picture.animated.FrameSamples
import dev.jordond.filmstrip.picture.animated.animatedPictureOf
import dev.jordond.filmstrip.picture.animated.compositeFrames
import dev.jordond.filmstrip.picture.pictureColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.IdentityHashMap

/**
 * What the ffmpeg backend draws for a still image clip, as [stillPicture] reads it.
 */
@InternalFilmstripApi
public sealed interface StillPicture {
  /**
   * A picture ffmpeg can open and repeat as the clip's frame.
   *
   * @property image The source ffmpeg opens. It is the original bytes when ffmpeg reads them as they are, and a
   * decoded sRGB PNG for a format ffmpeg cannot repeat or a picture whose colour is described.
   * @property size The size of [image] before [orientation] is applied, with any crop the container asks for already
   * cut.
   * @property orientation The turn and mirror still to apply to [image], which is [PictureOrientation.Normal] when the
   * decode already laid the samples out the way they are shown.
   * @property limits Each way the decode fell short of what the file stores.
   */
  @InternalFilmstripApi
  public class Drawn(
    public val image: ImageSource,
    public val size: Size,
    public val orientation: PictureOrientation,
    public val limits: List<Degradation> = emptyList(),
  ) : StillPicture

  /**
   * A picture that cannot be drawn.
   *
   * @property message The reason, as a sentence.
   */
  @InternalFilmstripApi
  public class Refused(
    public val message: String,
  ) : StillPicture

  /**
   * A picture whose decode was stopped at its deadline.
   *
   * @property timedOut The error the stop reports.
   */
  @InternalFilmstripApi
  public class Expired(
    public val timedOut: FilmstripError.TimedOut,
  ) : StillPicture
}

/**
 * Reads [image] for a still clip, with the same decode and colour rules an overlay picture follows.
 *
 * An animated picture gives its first frame. The returned [StillPicture.Drawn.orientation] is what the caller still
 * has to apply, so the picture is shown the way up its container asks for.
 *
 * @param decoder The toolchain's decoder, which reads the formats and colour descriptions ffmpeg cannot repeat.
 */
@InternalFilmstripApi
public suspend fun stillPicture(
  image: ImageSource,
  decoder: OverlayPictureDecoder,
): StillPicture =
  withContext(Dispatchers.IO) {
    firstCanvasOf(image, decoder)?.let { return@withContext it }
    when (val drawn = sdrOverlayImage(image, decoder)) {
      is SdrOverlayImage.Drawn -> {
        val shown = drawn.size
        if (shown == null) {
          StillPicture.Refused(UNSIZED_STILL)
        } else {
          StillPicture.Drawn(drawn.image, drawn.orientation.orientedSize(shown), drawn.orientation, drawn.limits)
        }
      }
      is SdrOverlayImage.Refused -> {
        StillPicture.Refused(drawn.message)
      }
      is SdrOverlayImage.Expired -> {
        StillPicture.Expired(drawn.timedOut)
      }
    }
  }

private fun firstCanvasOf(
  image: ImageSource,
  decoder: OverlayPictureDecoder,
): StillPicture? {
  val bytes = image.encodedBytes() ?: return null
  val whole = (animatedPictureOf(bytes) as? AnimatedRead.Animated)?.picture ?: return null
  val picture = AnimatedPicture(whole.canvas, whole.frames.take(1), whole.timeline, whole.orientation)
  val decoded = IdentityHashMap<ByteArray, DecodedPicture>()
  val stills = listOfNotNull((picture.frames.firstOrNull()?.pixels as? FramePixels.WebpStill)?.bytes)
  if (stills.isNotEmpty()) {
    when (val read = decodedInto(decoded, stills, decoder)) {
      is StoredRead.Expired -> return StillPicture.Expired(read.timedOut)
      is StoredRead.Undecoded -> return StillPicture.Refused(read.reason)
      is StoredRead.Undrawn -> return StillPicture.Refused(read.reason)
      else -> Unit
    }
  }

  var first: FrameSamples? = null
  val composited =
    compositeFrames(picture, decodeStill = { still -> decoded.remove(still)?.frameSamples() }) { index, canvas ->
      if (index == 0) first = FrameSamples(canvas.width, canvas.height, canvas.rgba.copyOf(), canvas.sixteenBit)
    }
  val canvas = first
  if (canvas == null) {
    return (composited as? CompositeResult.Refused)?.let { StillPicture.Refused(it.message) }
  }
  val size = Size(canvas.width, canvas.height)
  val color = pictureColor(bytes)
  val samples =
    if (canvas.sixteenBit) StoredSamples.Rgba16(canvas.rgba) else StoredSamples.Argb(canvas.rgba.packedTexels())
  val codes = samples.srgbCodes(color)
  val asStored = codes.contentEquals(samples.srgbCodes(null))
  val deep = (samples as? StoredSamples.Rgba16)?.takeIf { asStored }
  val png = deep?.let { rgba16Png(it.rgba, size) } ?: argbPng(codes, size)
  return StillPicture.Drawn(ImageSource.ofOwnedBytes(png), size, PictureOrientation.Normal)
}

private fun ShortArray.packedTexels(): IntArray =
  IntArray(size / TEXEL_SAMPLES) { texel ->
    val at = texel * TEXEL_SAMPLES
    (code(this[at + 3]) shl ALPHA_SHIFT) or (code(this[at]) shl RED_SHIFT) or (code(this[at + 1]) shl GREEN_SHIFT) or
      code(this[at + 2])
  }

private fun code(sample: Short): Int = ((sample.toInt() and WIDE_MASK) + WIDEN / 2) / WIDEN

private const val TEXEL_SAMPLES = 4
private const val WIDE_MASK = 0xFFFF
private const val WIDEN = 257
private const val ALPHA_SHIFT = 24
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8

private const val UNSIZED_STILL =
  "The still image could not be sized. This process cannot read its bytes and the toolchain gave no size for it. " +
    "Check that the path or URL is readable by this process."

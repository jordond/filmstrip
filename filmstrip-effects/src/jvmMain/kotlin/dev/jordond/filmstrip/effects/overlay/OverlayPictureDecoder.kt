package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.color.PictureColor
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.pictureColorFromDecodedPng
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.time.Duration

/**
 * Reads an overlay picture with the toolchain the backend draws pictures with.
 *
 * Every picture the catalogue decodes in this process comes here when the backend has a decoder, handed over as the
 * bytes one lowering read wherever those could be read, so its texels are the ones the toolchain draws, turned by no
 * orientation tag but a JPEG XL's, which its decoder applies itself. The caller lays them out by the orientation the
 * picture's bytes carry. An overlay on an HDR grade is decoded so its colors can be carried onto the grade's signal,
 * and a color-tagged picture is decoded on an SDR grade too, so its colors can be drawn the way its description defines
 * them, as is every AVIF and HEIC. A picture that is not decoded is measured here, which sizes it and shows it yields a
 * frame to draw.
 */
@InternalFilmstripApi
public interface OverlayPictureDecoder {
  /**
   * Decodes the first frame of [image] at the picture's own size, with the color description its decode carries.
   *
   * The samples come back as the picture stores them, turned by no orientation tag, converted to RGB the way the
   * toolchain converts them for an overlay and with no color management on the way. A JPEG XL is the exception and
   * comes back laid out by its codestream's orientation, since its decoder applies that whatever it is asked. The
   * description is the one the toolchain's decoder found, which is how a format that keeps it inside its codestream,
   * such as JPEG XL, reaches the caller.
   *
   * @return The picture, [OverlayPictureDecode.Undrawn] when its color is described in a way the toolchain does not
   * draw or it is an AVIF or HEIC whose `irot`, `imir` and `clap` cannot be dropped, or [OverlayPictureRead.Refused]
   * with the toolchain's reason when it cannot decode it, or [OverlayPictureRead.Expired] when it was stopped at its
   * deadline.
   */
  public fun decode(image: ImageSource): OverlayPictureDecode<DecodedPicture>

  /**
   * Decodes the first frame of every picture in [images], in order, each as [decode] does.
   *
   * A decoder that can read several pictures in one pass overrides this. The default calls [decode] once per picture.
   *
   * @return One result for each of [images], in the same order.
   */
  public fun decodeAll(images: List<ImageSource>): List<OverlayPictureDecode<DecodedPicture>> =
    images.map { decode(it) }

  /**
   * Reads the pixel size of [image]'s first frame as [decode] hands it back, as stored for every picture but a JPEG
   * XL.
   *
   * @return The size, or [OverlayPictureRead.Refused] with the toolchain's reason when it cannot read the picture, or
   * with core's sentence when it is an AVIF or HEIC whose `irot`, `imir` and `clap` cannot be dropped, or
   * [OverlayPictureRead.Expired] when it was stopped at its deadline.
   */
  public fun measure(image: ImageSource): OverlayPictureRead<Size>
}

/**
 * A picture an [OverlayPictureDecoder] decoded, as its stored samples and the color description its decode carried.
 *
 * @property size The first frame's size in pixels.
 * @property samples The first frame's samples as [OverlayPictureDecoder.decode] lays them out, one texel per pixel in
 * rows.
 * @property color How the decode describes the samples' color, or null when it carried no description.
 * @property limits Each way the toolchain decoded the picture short of what its file stores, as a cause the overlay
 * resolves degraded by, or empty when it decoded the picture as stored.
 */
@InternalFilmstripApi
public class DecodedPicture(
  public val size: Size,
  public val samples: StoredSamples,
  public val color: PictureColor?,
  public val limits: List<Degradation> = emptyList(),
)

/**
 * The picture a decoder wrote out as a PNG, with the color description it carried in `cICP` or `iCCP`.
 *
 * The samples are the ones the PNG stores, at the depth it stores them, so no profile riding with them converts them.
 * The description is read with [pictureColorFromDecodedPng] against the color channels the PNG stores, so a decoder
 * that writes a grey picture out as grey keeps a grey profile.
 *
 * @return The picture, or null when [streamedPng] does not read the PNG.
 */
@InternalFilmstripApi
public fun decodedPng(png: ByteArray): DecodedPicture? = decodedPng(ByteArrayInputStream(png))

/**
 * The picture a decoder writes out as a PNG on [png], read as it arrives and described as the byte array form
 * describes it.
 *
 * The PNG is never held whole. [streamedPng] reads it a row at a time into the samples handed back and reads the
 * stream to its end, so a child process writing it is never left blocked on a full pipe.
 *
 * @return The picture, or null when [streamedPng] does not read the PNG.
 */
@InternalFilmstripApi
public fun decodedPng(png: InputStream): DecodedPicture? {
  val read = streamedPng(png) ?: return null
  val color = pictureColorFromDecodedPng(read.described, read.colorChannels)
  return DecodedPicture(read.size, read.samples, color)
}

/**
 * What an [OverlayPictureDecoder] got out of decoding a picture, either an [OverlayPictureRead] or [Undrawn].
 *
 * [OverlayPictureDecoder.decode] hands this back. [OverlayPictureDecoder.measure] never looks at how the picture
 * describes its color, so it hands back an [OverlayPictureRead].
 */
@InternalFilmstripApi
public sealed interface OverlayPictureDecode<out T> {
  /**
   * The picture was not decoded, since its color is described in a way the toolchain does not draw as the description
   * defines it, or it is an AVIF or HEIC whose `irot`, `imir` and `clap` could not be dropped ahead of the decoder and
   * so could be turned another way than core turns it.
   *
   * @property reason What the description names and why it is not drawn, or core's sentence for the drop, a sentence
   * that reads on its own.
   */
  @InternalFilmstripApi
  public class Undrawn(
    public val reason: String,
  ) : OverlayPictureDecode<Nothing>
}

/**
 * What an [OverlayPictureDecoder] got out of a picture, either the value it read or the reason it could not.
 */
@InternalFilmstripApi
public sealed interface OverlayPictureRead<out T> : OverlayPictureDecode<T> {
  /**
   * The picture was read.
   *
   * @property value What was read out of it.
   */
  @InternalFilmstripApi
  public class Read<out T>(
    public val value: T,
  ) : OverlayPictureRead<T>

  /**
   * The picture could not be read.
   *
   * @property reason The toolchain's own account of why, as it wrote it.
   */
  @InternalFilmstripApi
  public class Refused(
    public val reason: String,
  ) : OverlayPictureRead<Nothing>

  /**
   * The toolchain was still reading the picture at its deadline and was stopped.
   *
   * @property operation The read that was stopped, the [FilmstripError.TimedOut.operation] it is refused with.
   * @property deadline How long the read was given.
   * @property reason Why the read was stopped, a sentence that reads on its own.
   */
  @InternalFilmstripApi
  public class Expired(
    public val operation: String,
    public val deadline: Duration,
    public val reason: String,
  ) : OverlayPictureRead<Nothing> {
    /**
     * The error an effect that rests on this read is refused with, naming [operation] and [deadline].
     *
     * @return A [FilmstripError.TimedOut] carrying [operation], [deadline] and [reason].
     */
    public fun timedOut(): FilmstripError.TimedOut = FilmstripError.TimedOut(operation, deadline, reason)
  }
}

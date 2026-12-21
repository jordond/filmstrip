package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import platform.CoreImage.CIImage

/**
 * What [decodeStillImage] makes of a still image.
 */
@InternalFilmstripApi
public sealed interface StillImage {
  /**
   * A picture turned upright, with its extent starting at the origin and its codes in the frame's color space.
   *
   * @property image The picture.
   */
  @InternalFilmstripApi
  public class Upright(
    public val image: CIImage,
  ) : StillImage

  /**
   * A picture that cannot be drawn.
   *
   * @property message The reason, as a sentence, or null when the file could not be read at all.
   */
  @InternalFilmstripApi
  public class Refused(
    public val message: String?,
  ) : StillImage
}

/**
 * Decodes [image] the way an overlay picture is decoded, for a still drawn as a clip.
 *
 * The decode applies the whole EXIF or HEIF orientation, mirror included, and converts a tagged picture to the sRGB
 * codes, which are then read as codes of [colorSpace]. On an HDR frame the picture is drawn at its own light for
 * [transfer]. An animated picture gives its first frame.
 *
 * @param colorSpace The color space of the frame the picture is drawn onto.
 * @param transfer The transfer function of an HDR frame, or null for an SDR one.
 */
@InternalFilmstripApi
public fun decodeStillImage(
  image: ImageSource,
  colorSpace: ColorSpace,
  transfer: HdrTransfer?,
): StillImage = image.read().asStill(colorSpace, transfer)

internal fun PictureRead<OverlayPixels>.asStill(
  colorSpace: ColorSpace,
  transfer: HdrTransfer?,
): StillImage =
  when (val read = this) {
    is PictureRead.Read -> {
      try {
        StillImage.Upright(read.value.enteringFrame(transfer, colorSpace))
      } catch (tooLarge: PictureTooLargeToDraw) {
        StillImage.Refused(tooLarge.message)
      }
    }
    PictureRead.Unreadable -> {
      StillImage.Refused(null)
    }
    is PictureRead.Unsupported -> {
      StillImage.Refused(read.message)
    }
    is PictureRead.Refused -> {
      StillImage.Refused(read.reason)
    }
  }

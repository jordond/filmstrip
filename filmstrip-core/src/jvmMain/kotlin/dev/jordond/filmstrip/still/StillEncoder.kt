package dev.jordond.filmstrip.still

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.geometry.Size

/**
 * Writes WebP on the JVM, where the JDK's ImageIO has no WebP writer.
 *
 * A frame carries the encoder of the backend that rendered it, so encoding a still reaches a writer without a registry.
 */
@InternalFilmstripApi
public interface StillEncoder {
  /**
   * Encodes one picture as WebP.
   *
   * @param rgba The pixels as tightly packed RGBA_8888, row-major, [size] wide and high.
   * @param size The size of the picture in pixels.
   * @param qualityPercent How much detail to keep, from 0 to 100.
   * @return The encoded bytes, why this encoder cannot write WebP, or why the write failed.
   */
  public suspend fun webp(
    rgba: ByteArray,
    size: Size,
    qualityPercent: Int,
  ): WebpBytes
}

/**
 * What a [StillEncoder] made of one picture.
 *
 * It holds the file, says the encoder cannot write WebP at all, or says the write failed on this picture.
 */
@InternalFilmstripApi
public sealed interface WebpBytes {
  /**
   * The picture was encoded.
   *
   * @property bytes The WebP file.
   */
  @InternalFilmstripApi
  public class Written(
    public val bytes: ByteArray,
  ) : WebpBytes

  /**
   * The encoder cannot write WebP at all, such as an ffmpeg built without `libwebp`.
   *
   * @property reason The encoder named as the subject of a sentence, such as "The ffmpeg at /usr/bin/ffmpeg, which has
   * no libwebp encoder,".
   */
  @InternalFilmstripApi
  public class Unavailable(
    public val reason: String,
  ) : WebpBytes

  /**
   * The encoder can write WebP and failed on this picture.
   *
   * @property error Why the write failed.
   */
  @InternalFilmstripApi
  public class Failed(
    public val error: FilmstripError,
  ) : WebpBytes
}

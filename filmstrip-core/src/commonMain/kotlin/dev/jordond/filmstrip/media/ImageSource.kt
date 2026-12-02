package dev.jordond.filmstrip.media

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * A still image, either composited over video as a watermark or shown on the timeline in its own
 * right.
 *
 * A reference to an image rather than decoded pixels, so a composition holding one stays cheap to
 * copy and to compare. The backend decodes it when it renders. Construct one through the companion
 * factories, which are also what a Swift caller uses.
 */
public sealed interface ImageSource {
  /**
   * An image file on disk.
   *
   * @property path A filesystem path, readable by the calling process.
   */
  @Poko
  public class Path(
    public val path: String,
  ) : ImageSource

  /**
   * A platform URI or URL string.
   *
   * @property uri An `android.net.Uri` string on Android, or an `NSURL` absolute string on Apple
   *   platforms.
   */
  @Poko
  public class Uri(
    public val uri: String,
  ) : ImageSource

  /**
   * Encoded image bytes, in any format the backend can decode.
   *
   * @property bytes The encoded image, still to be decoded by the backend.
   */
  @Poko
  public class Bytes(
    @Poko.ReadArrayContent public val bytes: ByteArray,
  ) : ImageSource

  public companion object {
    /**
     * An image read from [path].
     */
    public fun of(path: String): ImageSource = Path(path)

    /**
     * An image read from a platform URI or URL string.
     */
    public fun ofUri(uri: String): ImageSource = Uri(uri)

    /**
     * An image decoded from encoded [bytes].
     */
    public fun ofBytes(bytes: ByteArray): ImageSource = Bytes(bytes)
  }
}

/**
 * Renders an image source as a short string for an error message.
 *
 * A path or URI is itself, except a `data:` URI, whose payload is the picture. That one keeps its head and says how
 * long it was.
 */
@InternalFilmstripApi
public fun ImageSource.describe(): String =
  when (val arm = this) {
    is ImageSource.Path -> {
      arm.path
    }
    is ImageSource.Uri -> {
      if (arm.uri.isLongDataUri()) {
        "${arm.uri.take(
          DATA_URI_HEAD,
        )}... (${arm.uri.length} characters)"
      } else {
        arm.uri
      }
    }
    is ImageSource.Bytes -> {
      "bytes[${arm.bytes.size}]"
    }
  }

private fun String.isLongDataUri(): Boolean = length > DATA_URI_HEAD && startsWith("data:", ignoreCase = true)

private const val DATA_URI_HEAD = 48

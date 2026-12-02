@file:OptIn(ExperimentalObjCRefinement::class)

package dev.jordond.filmstrip.media

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * A still image, either composited over video as a watermark or shown on the timeline in its own
 * right.
 *
 * A reference to an image rather than decoded pixels, so a composition holding one stays cheap to
 * copy and to compare. The backend decodes it when it renders. Construct one through the companion
 * factories, which are also what a Swift caller uses.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
@SubclassOptInRequired(InternalFilmstripApi::class)
public interface ImageSource {
  /**
   * Returns this member's arm of [ImageSourceArm], the view filmstrip's own modules switch on.
   */
  @InternalFilmstripApi
  @HiddenFromObjC
  public fun arm(): ImageSourceArm

  /**
   * An image file on disk.
   *
   * @property path A filesystem path, readable by the calling process.
   */
  @Poko
  public class Path(
    public val path: String,
  ) : ImageSource {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): ImageSourceArm = ImageSourceArm.Path(this)
  }

  /**
   * A platform URI or URL string.
   *
   * @property uri An `android.net.Uri` string on Android, or an `NSURL` absolute string on Apple
   *   platforms.
   */
  @Poko
  public class Uri(
    public val uri: String,
  ) : ImageSource {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): ImageSourceArm = ImageSourceArm.Uri(this)
  }

  /**
   * Encoded image bytes, in any format the backend can decode.
   *
   * @property bytes The encoded image, still to be decoded by the backend.
   */
  @Poko
  public class Bytes(
    @Poko.ReadArrayContent public val bytes: ByteArray,
  ) : ImageSource {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): ImageSourceArm = ImageSourceArm.Bytes(this)
  }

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
 * The sealed view of [ImageSource] that filmstrip's own modules switch on, so a `when` over it lists every member.
 *
 * Each arm mirrors the member of [ImageSource] with the same name and is reached through [ImageSource.arm]. It shares
 * no supertype with [ImageSource], so a consumer's list of members still infers [ImageSource].
 */
@InternalFilmstripApi
@HiddenFromObjC
public sealed interface ImageSourceArm {
  /**
   * The arm of [ImageSource.Path].
   */
  @InternalFilmstripApi
  public class Path(
    public val source: ImageSource.Path,
  ) : ImageSourceArm

  /**
   * The arm of [ImageSource.Uri].
   */
  @InternalFilmstripApi
  public class Uri(
    public val source: ImageSource.Uri,
  ) : ImageSourceArm

  /**
   * The arm of [ImageSource.Bytes].
   */
  @InternalFilmstripApi
  public class Bytes(
    public val source: ImageSource.Bytes,
  ) : ImageSourceArm
}

/**
 * Renders an image source as a short string for an error message.
 *
 * A path or URI is itself, except a `data:` URI, whose payload is the picture. That one keeps its head and says how
 * long it was.
 */
@InternalFilmstripApi
public fun ImageSource.describe(): String =
  when (val arm = arm()) {
    is ImageSourceArm.Path -> {
      arm.source.path
    }
    is ImageSourceArm.Uri -> {
      if (arm.source.uri.isLongDataUri()) {
        "${arm.source.uri.take(
          DATA_URI_HEAD,
        )}... (${arm.source.uri.length} characters)"
      } else {
        arm.source.uri
      }
    }
    is ImageSourceArm.Bytes -> {
      "bytes[${arm.source.bytes.size}]"
    }
  }

private fun String.isLongDataUri(): Boolean = length > DATA_URI_HEAD && startsWith("data:", ignoreCase = true)

private const val DATA_URI_HEAD = 48

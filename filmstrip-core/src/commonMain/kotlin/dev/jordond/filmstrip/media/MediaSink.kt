@file:OptIn(ExperimentalObjCRefinement::class)

package dev.jordond.filmstrip.media

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * Defines where a media file should be exported to.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
@SubclassOptInRequired(InternalFilmstripApi::class)
public interface MediaSink {
  /**
   * Returns this member's arm of [MediaSinkArm], the view filmstrip's own modules switch on.
   */
  @InternalFilmstripApi
  @HiddenFromObjC
  public fun arm(): MediaSinkArm

  /**
   * A file on disk.
   *
   * @property path A filesystem path whose parent directory must exist and be writable.
   */
  @Poko
  public class Path(
    public val path: String,
  ) : MediaSink {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): MediaSinkArm = MediaSinkArm.Path(this)
  }

  /**
   * A platform-native destination.
   *
   * @property uri An `android.net.Uri` string on Android, or an `NSURL` absolute string on Apple platforms. The browser
   * ignores the one asked for and reports a `blob:` URL on the finished export, which the caller passes to
   * `URL.revokeObjectURL` once done with it.
   */
  @Poko
  public class Uri(
    public val uri: String,
  ) : MediaSink {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): MediaSinkArm = MediaSinkArm.Uri(this)
  }

  /**
   * A library-chosen temporary location, reported back on
   * [dev.jordond.filmstrip.export.ExportStatus.Success.output] as a resolved [Path].
   *
   * The file belongs to the caller once the export finishes: filmstrip never deletes it.
   */
  public data object Temporary : MediaSink {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): MediaSinkArm = MediaSinkArm.Temporary
  }

  public companion object {
    /**
     * A sink writing to [path].
     */
    public fun of(path: String): MediaSink = Path(path)

    /**
     * A sink writing to a platform URI or URL string.
     */
    public fun ofUri(uri: String): MediaSink = Uri(uri)

    /**
     * A sink writing to a library-chosen temporary file.
     */
    public fun temporary(): MediaSink = Temporary
  }
}

/**
 * The sealed view of [MediaSink] that filmstrip's own modules switch on, so a `when` over it lists every member.
 *
 * Each arm mirrors the member of [MediaSink] with the same name and is reached through [MediaSink.arm]. It shares no
 * supertype with [MediaSink], so a consumer's list of members still infers [MediaSink].
 */
@InternalFilmstripApi
@HiddenFromObjC
public sealed interface MediaSinkArm {
  /**
   * The arm of [MediaSink.Path].
   */
  @InternalFilmstripApi
  public class Path(
    public val source: MediaSink.Path,
  ) : MediaSinkArm

  /**
   * The arm of [MediaSink.Uri].
   */
  @InternalFilmstripApi
  public class Uri(
    public val source: MediaSink.Uri,
  ) : MediaSinkArm

  /**
   * The arm of [MediaSink.Temporary].
   */
  @InternalFilmstripApi
  public data object Temporary : MediaSinkArm
}

package dev.jordond.filmstrip.media

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * Defines where a media file should be exported to.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface MediaSink {
  /**
   * A file on disk.
   *
   * @property path A filesystem path whose parent directory must exist and be writable.
   */
  @Poko
  public class Path(
    public val path: String,
  ) : MediaSink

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
  ) : MediaSink

  /**
   * A library-chosen temporary location, reported back on
   * [dev.jordond.filmstrip.export.ExportStatus.Success.output] as a resolved [Path].
   *
   * The file belongs to the caller once the export finishes: filmstrip never deletes it.
   */
  public data object Temporary : MediaSink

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

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [MediaSink]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public class Unlisted private constructor() : MediaSink
}

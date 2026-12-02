package dev.jordond.filmstrip.media

import dev.drewhamilton.poko.Poko

/**
 * Defines where a media file should be exported to.
 *
 * Where it was actually written comes back as a [MediaOutput].
 *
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
   * ignores the one asked for and reports a [MediaOutput.ObjectUrl] on the finished export.
   */
  @Poko
  public class Uri(
    public val uri: String,
  ) : MediaSink

  /**
   * A library-chosen temporary location, reported back on
   * [dev.jordond.filmstrip.export.ExportStatus.Success.output] as the [MediaOutput.File] it resolved to. A browser
   * downloads it instead and reports a [MediaOutput.Download].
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
}

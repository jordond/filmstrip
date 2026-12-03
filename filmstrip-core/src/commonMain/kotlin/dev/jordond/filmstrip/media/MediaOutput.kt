package dev.jordond.filmstrip.media

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * Where a finished export or still ended up.
 *
 * A [MediaSink] is what the caller asks for, and this is what was written. A [MediaSink.Temporary] request comes back
 * as the [File] it resolved to, and a browser, which has no filesystem, answers with an [ObjectUrl] or a [Download].
 *
 * Only filmstrip builds one. A test makes its own with the `test…Output` functions from `filmstrip-testing`.
 */
@Immutable
public sealed interface MediaOutput {
  /**
   * A file on disk, on the JVM, Android and Apple platforms.
   *
   * @property path The file's path.
   */
  @Immutable
  @Poko
  public class File
    @InternalFilmstripApi
    constructor(
      public val path: String,
    ) : MediaOutput

  /**
   * A platform-native destination, as the [MediaSink.Uri] that asked for it named it.
   *
   * @property uri An `android.net.Uri` string on Android, or an `NSURL` absolute string on Apple platforms.
   */
  @Immutable
  @Poko
  public class Uri
    @InternalFilmstripApi
    constructor(
      public val uri: String,
    ) : MediaOutput

  /**
   * A `blob:` URL in a browser, the answer to a [MediaSink.Uri] there.
   *
   * The blob belongs to the caller, who passes [url] to `URL.revokeObjectURL` once done with it.
   *
   * @property url The `blob:` URL.
   */
  @Immutable
  @Poko
  public class ObjectUrl
    @InternalFilmstripApi
    constructor(
      public val url: String,
    ) : MediaOutput

  /**
   * A file a browser handed to its downloads, the answer to a [MediaSink.Path] or [MediaSink.Temporary] there.
   *
   * Nothing is left for the page to read back.
   *
   * @property fileName The name the download was offered under.
   */
  @Immutable
  @Poko
  public class Download
    @InternalFilmstripApi
    constructor(
      public val fileName: String,
    ) : MediaOutput
}

/**
 * Reads this output back as a source, to probe it, preview it or edit it again.
 *
 * @return The source the written file is read from, or null for a [MediaOutput.Download], which the page cannot read.
 */
public fun MediaOutput.toSourceOrNull(): MediaSource? =
  when (val arm = this) {
    is MediaOutput.File -> MediaSource.Path(arm.path)
    is MediaOutput.Uri -> MediaSource.Uri(arm.uri)
    is MediaOutput.ObjectUrl -> MediaSource.Uri(arm.url)
    is MediaOutput.Download -> null
  }

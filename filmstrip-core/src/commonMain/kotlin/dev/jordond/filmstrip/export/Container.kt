package dev.jordond.filmstrip.export

import androidx.compose.runtime.Immutable
import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * The file format an export writes its streams into.
 *
 * Each backend writes some of these and refuses the rest when the export is planned, as does a container that cannot
 * carry a codec the spec names.
 */
@Immutable
public sealed interface Container {
  /**
   * An MPEG-4 file, which every backend writes.
   */
  @Immutable
  public data object Mp4 : Container

  /**
   * A QuickTime file.
   */
  @Immutable
  public data object Mov : Container

  /**
   * A WebM file, which carries VP8, VP9 or AV1 video and Opus or Vorbis audio only.
   */
  @Immutable
  public data object WebM : Container
}

/**
 * The extension a file written in this container is named with, without a leading dot.
 *
 * An MP4 with no video track is named `m4a`, the extension a player expects such a file to carry.
 *
 * @param audioOnly Whether the file has no video track.
 */
public fun Container.fileExtension(audioOnly: Boolean = false): String =
  when (this) {
    Container.Mp4 -> if (audioOnly) EXTENSION_M4A else EXTENSION_MP4
    Container.Mov -> EXTENSION_MOV
    Container.WebM -> EXTENSION_WEBM
  }

internal const val EXTENSION_MP4 = "mp4"
internal const val EXTENSION_MOV = "mov"
internal const val EXTENSION_M4A = "m4a"
internal const val EXTENSION_3GP = "3gp"
internal const val EXTENSION_WEBM = "webm"

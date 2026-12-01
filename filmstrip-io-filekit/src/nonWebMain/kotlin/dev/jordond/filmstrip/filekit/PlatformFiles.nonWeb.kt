package dev.jordond.filmstrip.filekit

import dev.jordond.filmstrip.internal.unlisted
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSource
import io.github.vinceglb.filekit.PlatformFile

/**
 * Hands an export result back to FileKit, for a share sheet or a save dialog.
 *
 * Android, Apple and the JVM only. A browser output is a download or a `blob:` URL rather than a file, so there is
 * nothing to hand back there.
 *
 * @throws IllegalArgumentException on a [MediaOutput.Uri] this platform cannot parse. Which uris
 *   those are is per platform, since each one hands the string to its own URL type.
 * @throws IllegalStateException on a [MediaOutput.ObjectUrl] or [MediaOutput.Download], which only a browser reports.
 */
public fun MediaOutput.toPlatformFile(): PlatformFile =
  when (this) {
    is MediaOutput.File -> platformFileAt(path)
    is MediaOutput.Uri -> platformFileOf(uri)
    is MediaOutput.ObjectUrl, is MediaOutput.Download -> error("A browser output names no file on this platform.")
    is MediaOutput.Unlisted -> unlisted()
  }

internal expect fun platformFileAt(path: String): PlatformFile

internal expect fun platformFileOf(uri: String): PlatformFile

/**
 * Does nothing.
 *
 * A source built here is a path or a platform uri, neither of which holds anything open. Only a
 * browser mints something that has to be freed.
 */
public actual fun releasePicked(source: MediaSource) {}

/**
 * Does nothing either.
 *
 * A still built here holds nothing open, the same as a video source.
 */
public actual fun releasePicked(source: ImageSource) {}

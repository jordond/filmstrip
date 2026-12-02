package dev.jordond.filmstrip.filekit

import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSinkArm
import dev.jordond.filmstrip.media.MediaSource
import io.github.vinceglb.filekit.PlatformFile

/**
 * Hands an export result back to FileKit, for a share sheet or a save dialog.
 *
 * Android, Apple and the JVM only. A browser sink names a download rather than a file that already
 * exists, so there is nothing to hand back there.
 *
 * @throws IllegalArgumentException on a [MediaSink.Uri] this platform cannot parse. Which uris
 *   those are is per platform, since each one hands the string to its own URL type.
 * @throws IllegalStateException on [MediaSink.Temporary], which is a request rather than a
 *   location. Read the resolved path off `ExportStatus.Success.output` instead.
 */
public fun MediaSink.toPlatformFile(): PlatformFile =
  when (val arm = arm()) {
    is MediaSinkArm.Path -> platformFileAt(arm.source.path)
    is MediaSinkArm.Uri -> platformFileOf(arm.source.uri)
    is MediaSinkArm.Temporary -> error("A temporary sink has no location until the export resolves it.")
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

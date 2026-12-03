package dev.jordond.filmstrip.filekit

import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSource
import io.github.vinceglb.filekit.PlatformFile

/**
 * Hands an export result back to FileKit, for a share sheet or a save dialog, or null when it names no file here.
 *
 * Android, Apple and the JVM only. The result is null for a [MediaOutput.ObjectUrl] or a [MediaOutput.Download], which
 * only a browser reports, since a download or a `blob:` URL is not a file. It is also null for a [MediaOutput.Uri]
 * this platform cannot parse. Which uris those are is per platform, since each one hands the string to its own URL
 * type. A caller tells the two causes apart by the output's arm.
 *
 * @return The file the output names, or null for a browser output or an unparseable uri.
 */
public fun MediaOutput.toPlatformFileOrNull(): PlatformFile? =
  when (val arm = this) {
    is MediaOutput.File -> platformFileAt(arm.path)
    is MediaOutput.Uri -> platformFileOf(arm.uri)
    is MediaOutput.ObjectUrl, is MediaOutput.Download -> null
  }

internal expect fun platformFileAt(path: String): PlatformFile

internal expect fun platformFileOf(uri: String): PlatformFile?

internal expect fun unparseableUriMessage(uri: String): String

internal const val BROWSER_OUTPUT: String = "A browser output names no file on this platform."

/**
 * Does nothing.
 *
 * A source built here is a path or a platform uri, neither of which holds anything open. Only a
 * browser mints something that has to be freed.
 */
public actual fun revokePickedUrl(source: MediaSource) {}

/**
 * Does nothing either.
 *
 * A still built here holds nothing open, the same as a video source.
 */
public actual fun revokePickedUrl(source: ImageSource) {}

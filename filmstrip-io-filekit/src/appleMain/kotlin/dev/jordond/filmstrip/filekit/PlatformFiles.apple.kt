package dev.jordond.filmstrip.filekit

import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import io.github.vinceglb.filekit.PlatformFile
import platform.Foundation.NSURL

/**
 * Reads this file as video.
 *
 * A URL the document picker returned is security-scoped and FileKit does not hold that scope open,
 * so wrap the export in `withScopedAccess` or the backend opens nothing. A URL from the photo
 * picker is a copy in the app's temporary directory and needs no scope.
 */
public actual fun PlatformFile.toMediaSource(): MediaSource =
  nsUrl.filePath()?.let(MediaSource::ofPath) ?: MediaSource.ofUri(nsUrl.absoluteString.orEmpty())

public actual fun PlatformFile.toImageSource(): ImageSource =
  nsUrl.filePath()?.let(ImageSource::ofPath) ?: ImageSource.ofUri(nsUrl.absoluteString.orEmpty())

public actual fun PlatformFile.toMediaSink(): MediaSink =
  nsUrl.filePath()?.let(MediaSink::ofPath) ?: MediaSink.ofUri(nsUrl.absoluteString.orEmpty())

internal actual fun platformFileAt(path: String): PlatformFile = PlatformFile(NSURL.fileURLWithPath(path))

internal actual fun platformFileOf(uri: String): PlatformFile? = NSURL.URLWithString(uri)?.let(::PlatformFile)

internal actual fun unparseableUriMessage(uri: String): String = "$uri is not a URL."

private fun NSURL.filePath(): String? = path?.takeIf { isFileURL() }

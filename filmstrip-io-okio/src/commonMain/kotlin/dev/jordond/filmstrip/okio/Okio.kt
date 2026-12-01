package dev.jordond.filmstrip.okio

import dev.jordond.filmstrip.internal.unlisted
import dev.jordond.filmstrip.media.FormatHint
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import okio.BufferedSource
import okio.ByteString
import okio.Path
import okio.Path.Companion.toPath

// FileSystem is not touched here. An okio Path renders as the platform path the engine opens, so
// there is no sink from a Sink either: export to MediaSink.Temporary and copy the result with a
// FileSystem of your own.

/**
 * Reads video from this path.
 *
 * The path is passed through as its own string, so it means whatever the platform's filesystem
 * means by it. A browser reads no path at all, and the capabilities table lists which backend takes
 * which arm.
 */
public fun Path.toMediaSource(): MediaSource = MediaSource.of(toString())

/**
 * Reads a still image from this path, for a watermark or a title card.
 *
 * The path is passed through as its own string, the way [toMediaSource] passes it.
 */
public fun Path.toImageSource(): ImageSource = ImageSource.of(toString())

/**
 * Writes an export to this path.
 *
 * The parent directory has to exist and be writable. The path is passed through as its own string,
 * the way [toMediaSource] passes it.
 */
public fun Path.toMediaSink(): MediaSink = MediaSink.of(toString())

/**
 * Reads the path an export or a still was written to.
 *
 * Only a [MediaOutput.File] names a path. A [MediaOutput.Uri] is left to the platform that reads it, and a browser's
 * outputs name no file at all.
 *
 * @return The written file's path, or null when the output is not a file.
 */
public fun MediaOutput.toPathOrNull(): Path? =
  when (this) {
    is MediaOutput.File -> path.toPath()
    is MediaOutput.Uri, is MediaOutput.ObjectUrl, is MediaOutput.Download -> null
    is MediaOutput.Unlisted -> unlisted()
  }

/**
 * Reads the whole of this source into a media source, consuming it.
 *
 * Every byte lands in memory at once, so this is for small assets and for the browser, where a path
 * means nothing.
 *
 * @param hint What container the bytes hold, or null to let the backend sniff it.
 */
public fun BufferedSource.readMediaSource(hint: FormatHint? = null): MediaSource =
  MediaSource.ofBytes(readByteArray(), hint)

/**
 * Reads the whole of this source into an image source, consuming it.
 *
 * Every byte lands in memory at once, the way [readMediaSource] reads them.
 */
public fun BufferedSource.readImageSource(): ImageSource = ImageSource.ofBytes(readByteArray())

/**
 * Reads these bytes as media.
 *
 * The array is copied out of the string, so the source owns its own bytes from here.
 *
 * @param hint What container the bytes hold, or null to let the backend sniff it.
 */
public fun ByteString.toMediaSource(hint: FormatHint? = null): MediaSource = MediaSource.ofBytes(toByteArray(), hint)

/**
 * Reads these bytes as a still image.
 *
 * The array is copied out of the string, the way [toMediaSource] copies it.
 */
public fun ByteString.toImageSource(): ImageSource = ImageSource.ofBytes(toByteArray())

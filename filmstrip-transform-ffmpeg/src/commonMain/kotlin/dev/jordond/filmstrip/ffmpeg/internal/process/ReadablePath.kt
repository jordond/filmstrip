package dev.jordond.filmstrip.ffmpeg.internal.process

import dev.jordond.filmstrip.media.MediaBytesFile
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.filePathOf

internal const val READS_FILES: String =
  "This backend reads files. Use a path, a file:// URI or in-memory bytes."

internal fun readablePath(
  source: MediaSource,
  bytesRoot: BytesRoot = DEFAULT_BYTES_ROOT,
): String? =
  when (val arm = source) {
    is MediaSource.Path -> arm.path
    is MediaSource.Uri -> filePathOf(arm.uri) ?: arm.uri.takeIf { !it.contains("://") }
    is MediaSource.Bytes -> bytesRoot.fileFor(arm)
    is MediaSource.Image -> null
    is MediaSource.Solid -> null
  }

package dev.jordond.filmstrip.docs.guides

import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.media.FormatHint
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource

internal fun sources(bytes: ByteArray): List<MediaSource> {
  // region sources
  val fromPath = MediaSource.ofPath("/path/to/clip.mp4")
  val fromUri = MediaSource.ofUri("content://media/external/video/media/42")
  val fromBytes = MediaSource.ofBytes(bytes, hint = FormatHint.Mp4)
  // endregion
  return listOf(fromPath, fromUri, fromBytes)
}

internal fun sinks(): List<MediaSink> {
  // region sinks
  val toPath = MediaSink.ofPath("/path/to/out.mp4")
  val toUri = MediaSink.ofUri("content://media/external/video/media/43")
  val toTemporary = MediaSink.temporary()
  // endregion
  return listOf(toPath, toUri, toTemporary)
}

internal fun temporaryOutput(status: ExportStatus) {
  // region temporary-output
  if (status is ExportStatus.Success) {
    when (val written = status.output) {
      is MediaOutput.File -> println("Exported to ${written.path}")
      is MediaOutput.Uri -> println("Exported to ${written.uri}")
      is MediaOutput.ObjectUrl -> println("Exported, open ${written.url} and revoke it when done")
      is MediaOutput.Download -> println("Downloaded as ${written.fileName}")
      else -> println("Exported to $written")
    }
  }
  // endregion
}

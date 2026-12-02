package dev.jordond.filmstrip.avfoundation.internal.writer

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.internal.AppleScratch
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.sinkParentRefusal
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSUUID

@OptIn(ExperimentalForeignApi::class)
internal class AvDestination(
  val url: NSURL,
  val path: String,
  private val reported: MediaOutput,
) {
  val output: MediaOutput get() = reported

  fun asSource(): MediaSource = MediaSource.Path(path)

  fun discard() {
    NSFileManager.defaultManager.removeItemAtURL(url, error = null)
  }
}

internal sealed interface DestinationResult {
  class Ready(
    val destination: AvDestination,
  ) : DestinationResult

  class Failed(
    val error: FilmstripError,
  ) : DestinationResult
}

@OptIn(ExperimentalForeignApi::class)
internal fun resolveDestination(
  sink: MediaSink,
  extension: String,
): DestinationResult =
  when (val arm = sink) {
    is MediaSink.Path -> {
      forFile(arm.path, MediaOutput.File(arm.path))
    }
    is MediaSink.Temporary -> {
      val path = AppleScratch.defaultRoot + "filmstrip-" + NSUUID().UUIDString() + "." + extension
      DestinationResult.Ready(AvDestination(NSURL.fileURLWithPath(path), path, MediaOutput.File(path)))
    }
    is MediaSink.Uri -> {
      forUri(arm.uri)
    }
  }

@OptIn(ExperimentalForeignApi::class)
private fun forUri(uri: String): DestinationResult {
  val parsed =
    NSURL.URLWithString(uri)
      ?: return DestinationResult.Failed(FilmstripError.SinkUnwritable(uri, NOT_A_URL))

  if (!parsed.isFileURL()) {
    return DestinationResult.Failed(FilmstripError.SinkUnwritable(uri, NOT_A_FILE_URL))
  }

  val path = parsed.path ?: return DestinationResult.Failed(FilmstripError.SinkUnwritable(uri, NO_PATH))
  return forFile(path, MediaOutput.Uri(uri))
}

@OptIn(ExperimentalForeignApi::class)
private fun forFile(
  path: String,
  reported: MediaOutput,
): DestinationResult =
  sinkParentRefusal(path)?.let { DestinationResult.Failed(it) }
    ?: DestinationResult.Ready(AvDestination(NSURL.fileURLWithPath(path), path, reported))

private const val NOT_A_URL = "The destination is not a valid URL."

private const val NOT_A_FILE_URL =
  "This backend writes to file URLs only. Copy the result out of a MediaSink.Temporary export to " +
    "reach a photo library or an iCloud container."

private const val NO_PATH = "The file URL names no path."

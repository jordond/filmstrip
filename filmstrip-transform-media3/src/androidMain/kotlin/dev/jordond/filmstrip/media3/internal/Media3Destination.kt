package dev.jordond.filmstrip.media3.internal

import android.content.Context
import android.net.Uri
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.sinkParentRefusal
import dev.jordond.filmstrip.media.writeContentUri
import java.io.File
import java.io.IOException

internal class Media3Destination(
  val path: String,
  private val context: Context,
  private val target: Uri?,
  private val reported: MediaOutput,
) {
  fun publish(): PublishResult {
    val destination = target ?: return PublishResult.Success(reported)

    return try {
      val refused =
        context.contentResolver.writeContentUri(destination) { out -> File(path).inputStream().use { it.copyTo(out) } }
      if (refused == null) PublishResult.Success(reported) else PublishResult.Failure(refused)
    } finally {
      discard()
    }
  }

  fun discard() {
    File(path).delete()
  }

  sealed interface PublishResult {
    class Success(
      val output: MediaOutput,
    ) : PublishResult

    class Failure(
      val error: FilmstripError,
    ) : PublishResult
  }
}

internal sealed interface DestinationResult {
  class Ready(
    val destination: Media3Destination,
  ) : DestinationResult

  class Failed(
    val error: FilmstripError,
  ) : DestinationResult
}

internal fun resolveDestination(
  context: Context,
  sink: MediaSink,
  extension: String,
): DestinationResult =
  when (val arm = sink) {
    is MediaSink.Path -> {
      context.forFile(arm.path, MediaOutput.File(arm.path))
    }
    is MediaSink.Temporary -> {
      context.forScratch(target = null, reported = null, extension)
    }
    is MediaSink.Uri -> {
      context.forUri(arm.uri, extension)
    }
  }

private fun Context.forUri(
  uri: String,
  extension: String,
): DestinationResult {
  val parsed = runCatching { Uri.parse(uri) }.getOrNull()
  val scheme = parsed?.scheme

  return when {
    parsed == null -> {
      DestinationResult.Failed(
        FilmstripError.SinkUnwritable(uri, "The destination is not a valid URI."),
      )
    }
    scheme != null && scheme != "file" -> {
      forScratch(target = parsed, reported = MediaOutput.Uri(uri), extension)
    }
    parsed.path == null -> {
      DestinationResult.Failed(FilmstripError.SinkUnwritable(uri, "The file URI names no path."))
    }
    else -> {
      forFile(parsed.path.orEmpty(), MediaOutput.Uri(uri))
    }
  }
}

private fun Context.forFile(
  path: String,
  reported: MediaOutput,
): DestinationResult =
  sinkParentRefusal(path)?.let { DestinationResult.Failed(it) }
    ?: DestinationResult.Ready(Media3Destination(path, this, target = null, reported = reported))

private fun Context.forScratch(
  target: Uri?,
  reported: MediaOutput?,
  extension: String,
): DestinationResult =
  try {
    val file = File.createTempFile("filmstrip-", ".$extension", cacheDir)
    DestinationResult.Ready(Media3Destination(file.path, this, target, reported ?: MediaOutput.File(file.path)))
  } catch (failure: IOException) {
    DestinationResult.Failed(
      FilmstripError.SinkUnwritable(
        cacheDir.path,
        failure.message ?: "A temporary file could not be created in the cache directory.",
      ),
    )
  }

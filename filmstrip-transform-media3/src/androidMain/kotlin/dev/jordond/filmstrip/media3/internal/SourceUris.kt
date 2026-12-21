package dev.jordond.filmstrip.media3.internal

import android.content.Context
import android.net.Uri
import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.internal.AndroidScratch
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import java.io.File

internal fun MediaSource.toAndroidUri(): Uri =
  when (val arm = this) {
    is MediaSource.Path -> {
      Uri.fromFile(File(arm.path))
    }
    is MediaSource.Uri -> {
      Uri.parse(arm.uri)
    }
    is MediaSource.Bytes -> {
      cached { context -> AndroidScratch.fileFor(context, arm) }
    }
    is MediaSource.Image -> {
      throw Media3LoweringFailure(
        FilmstripError.Underlying(
          null,
          "${arm.image.describe()} is a still, which is not lowered as a plain URI.",
        ),
      )
    }
    is MediaSource.Solid -> {
      throw Media3LoweringFailure(FilmstripError.Underlying(null, "${describe()} has no file to open as a URI."))
    }
  }

internal fun ImageSource.toAndroidUri(format: String?): Uri =
  when (val arm = this) {
    is ImageSource.Path -> {
      Uri.fromFile(File(arm.path))
    }
    is ImageSource.Uri -> {
      Uri.parse(arm.uri)
    }
    is ImageSource.Bytes -> {
      val extension =
        format
          ?: throw Media3LoweringFailure(
            FilmstripError.Underlying(
              null,
              "A still handed over as bytes is written to a temporary file before it is encoded, " +
                "and nothing that read it named the format to write it under.",
            ),
          )
      cached { context -> AndroidScratch.fileFor(context, arm.unsafeBytes(), extension) }
    }
  }

private fun cached(write: (Context) -> File): Uri {
  val context =
    FilmstripContext.get()
      ?: throw Media3LoweringFailure(
        FilmstripError.ContextMissing(
          "An in-memory source is written to a temporary file before it is encoded, and " +
            FilmstripContext.MISSING_CONTEXT,
        ),
      )

  return try {
    Uri.fromFile(write(context))
  } catch (failure: MediaBytesFileFailure) {
    throw Media3LoweringFailure(FilmstripError.SourceUnreadable(failure.source, failure.message))
  }
}

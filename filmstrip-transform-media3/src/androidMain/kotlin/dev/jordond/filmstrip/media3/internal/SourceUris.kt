package dev.jordond.filmstrip.media3.internal

import android.content.Context
import android.net.Uri
import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.internal.AndroidScratch
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.ImageSourceArm
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.MediaSourceArm
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import java.io.File

internal fun MediaSource.toAndroidUri(): Uri =
  when (val arm = arm()) {
    is MediaSourceArm.Path -> {
      Uri.fromFile(File(arm.source.path))
    }
    is MediaSourceArm.Uri -> {
      Uri.parse(arm.source.uri)
    }
    is MediaSourceArm.Bytes -> {
      // The probe already wrote this to the cache under a name taken from the bytes themselves, so
      // this finds the file rather than writing a second copy of it.
      cached { context -> AndroidScratch.fileFor(context, arm.source) }
    }
    is MediaSourceArm.Image -> {
      // Lowered by imageItem, which reaches the still through ImageSource.toAndroidUri instead.
      throw Media3LoweringFailure(
        FilmstripError.Underlying(
          null,
          "${arm.source.image.describe()} is a still, which is not lowered as a plain URI.",
        ),
      )
    }
    is MediaSourceArm.Solid -> {
      throw Media3LoweringFailure(FilmstripError.Underlying(null, "${describe()} has no file to open as a URI."))
    }
  }

/**
 * The URI media3 opens a still through, written to the cache first when the still is bytes.
 *
 * @param format The still format the probe named, used as the extension a cached copy is written
 *   under.
 */
internal fun ImageSource.toAndroidUri(format: String?): Uri =
  when (val arm = arm()) {
    is ImageSourceArm.Path -> {
      Uri.fromFile(File(arm.source.path))
    }
    is ImageSourceArm.Uri -> {
      Uri.parse(arm.source.uri)
    }
    is ImageSourceArm.Bytes -> {
      val extension =
        format
          ?: throw Media3LoweringFailure(
            FilmstripError.Underlying(
              null,
              "A still handed over as bytes is written to a temporary file before it is encoded, " +
                "and nothing that read it named the format to write it under.",
            ),
          )
      cached { context -> AndroidScratch.fileFor(context, arm.source.bytes, extension) }
    }
  }

/**
 * The URI of the file [write] put the bytes in.
 */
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

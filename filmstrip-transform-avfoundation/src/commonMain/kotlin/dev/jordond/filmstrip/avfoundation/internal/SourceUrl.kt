package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.internal.AppleScratch
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import platform.Foundation.NSURL

/**
 * The URL AVFoundation opens this source through.
 */
internal fun MediaSource.toNSURL(bytesRoot: String = AppleScratch.defaultRoot): NSURL =
  when (val arm = this) {
    is MediaSource.Path -> {
      NSURL.fileURLWithPath(arm.path)
    }
    is MediaSource.Uri -> {
      NSURL.URLWithString(arm.uri)
        ?: throw AvLoweringFailure(
          FilmstripError.SourceUnreadable(arm.uri, "${arm.uri} is not a URL AVFoundation can open."),
        )
    }
    is MediaSource.Bytes -> {
      AppleScratch.urlFor(arm, bytesRoot)
    }
    is MediaSource.Image -> {
      throw AvLoweringFailure(
        FilmstripError.Underlying(
          null,
          "${arm.image.describe()} is a still, which takes its slot from a generated segment and is " +
            "drawn by the filter handler rather than opened as an asset.",
        ),
      )
    }
    is MediaSource.Solid -> {
      throw AvLoweringFailure(FilmstripError.Underlying(null, "${describe()} has no file to open as an asset."))
    }
  }

package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.internal.AppleScratch
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.MediaSourceArm
import dev.jordond.filmstrip.media.describe
import platform.Foundation.NSURL

/**
 * The URL AVFoundation opens this source through.
 */
internal fun MediaSource.toNSURL(bytesRoot: String = AppleScratch.defaultRoot): NSURL =
  when (val arm = arm()) {
    is MediaSourceArm.Path -> {
      NSURL.fileURLWithPath(arm.source.path)
    }
    is MediaSourceArm.Uri -> {
      NSURL.URLWithString(arm.source.uri)
        ?: throw AvLoweringFailure(
          FilmstripError.SourceUnreadable(arm.source.uri, "${arm.source.uri} is not a URL AVFoundation can open."),
        )
    }
    is MediaSourceArm.Bytes -> {
      AppleScratch.urlFor(arm.source, bytesRoot)
    }
    is MediaSourceArm.Image -> {
      throw AvLoweringFailure(
        FilmstripError.Underlying(
          null,
          "${arm.source.image.describe()} is a still, which takes its slot from a generated segment and is " +
            "drawn by the filter handler rather than opened as an asset.",
        ),
      )
    }
    is MediaSourceArm.Solid -> {
      throw AvLoweringFailure(FilmstripError.Underlying(null, "${describe()} has no file to open as an asset."))
    }
  }

package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.internal.AppleScratch
import dev.jordond.filmstrip.internal.SourceLeases
import dev.jordond.filmstrip.internal.SourceRemuxFailure
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import platform.Foundation.NSURL

internal suspend fun SourceLeases.acquire(
  resolved: ResolvedComposition,
  bytesRoot: String,
) {
  resolved.tracks
    .flatMap { track -> track.clips.map { it.source } }
    .distinct()
    .forEach { acquire(it, bytesRoot) }
}

internal suspend fun SourceLeases.urlOf(
  source: MediaSource,
  bytesRoot: String,
): NSURL {
  acquire(source, bytesRoot)
  return source.toNSURL(this, bytesRoot)
}

private suspend fun SourceLeases.acquire(
  source: MediaSource,
  bytesRoot: String,
) {
  if (source !is MediaSource.Path && source !is MediaSource.Uri && source !is MediaSource.Bytes) return
  try {
    AppleScratch.openableUrl(source, this, bytesRoot)
  } catch (failure: SourceRemuxFailure) {
    throw AvLoweringFailure(FilmstripError.SourceUnreadable(failure.source, failure.message))
  }
}

internal fun MediaSource.toNSURL(
  leases: SourceLeases,
  bytesRoot: String = AppleScratch.defaultRoot,
): NSURL =
  when (val arm = this) {
    is MediaSource.Path, is MediaSource.Uri, is MediaSource.Bytes -> {
      val url =
        try {
          AppleScratch.preparedUrl(arm, leases, bytesRoot)
        } catch (failure: SourceRemuxFailure) {
          throw AvLoweringFailure(FilmstripError.SourceUnreadable(failure.source, failure.message))
        }
      url ?: throw AvLoweringFailure(
        FilmstripError.SourceUnreadable(arm.describe(), "${arm.describe()} is not a URL AVFoundation can open."),
      )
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

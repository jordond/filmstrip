package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.media.probeSolid

internal actual class PlatformProber actual constructor() {
  actual suspend fun read(source: MediaSource): SourceRead = answer(source).toSourceRead()

  private suspend fun answer(source: MediaSource): ProbeResult =
    when (val arm = source) {
      is MediaSource.Image -> {
        probeImage(arm)
      }
      is MediaSource.Solid -> {
        probeSolid(arm)
      }
      is MediaSource.Path, is MediaSource.Uri, is MediaSource.Bytes -> {
        ProbeResult.Failure(
          FilmstripError.BackendMissing(
            artifact = EXPORT_BACKEND.artifact,
            message =
              "`probe` needs a demuxer in a browser, and filmstrip-core carries none. Add " +
                "${EXPORT_BACKEND.artifact}, which registers itself and reads metadata with mediabunny, or call " +
                "${EXPORT_BACKEND.registration} on a builder with autoRegister(false).",
          ),
        )
      }
    }
}

package dev.jordond.filmstrip.docs.guides

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.ffmpeg.FfmpegConfig
import dev.jordond.filmstrip.ffmpeg.bundled.ffmpegBundledBackend
import dev.jordond.filmstrip.ffmpeg.ffmpegBackend

internal fun setupFfmpeg(): Filmstrip {
  // region setup-ffmpeg
  val filmstrip =
    Filmstrip {
      ffmpegBackend(
        FfmpegConfig(
          executablePath = "/opt/homebrew/bin/ffmpeg",
          probePath = "/opt/homebrew/bin/ffprobe",
        ),
      )
    }
  // endregion
  return filmstrip
}

internal fun setupFfmpegBundled(): Filmstrip {
  // region setup-ffmpeg-bundled
  val filmstrip =
    Filmstrip {
      autoRegister(false)
      ffmpegBundledBackend()
    }
  // endregion
  return filmstrip
}

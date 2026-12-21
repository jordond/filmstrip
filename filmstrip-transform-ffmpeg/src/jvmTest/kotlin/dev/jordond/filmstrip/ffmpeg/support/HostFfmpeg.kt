package dev.jordond.filmstrip.ffmpeg.support

import java.io.File

internal val hostFfmpeg: String by lazy {
  checkNotNull(System.getProperty("filmstrip.ffmpeg")) {
    "filmstrip.ffmpeg is not set. Run these tests through Gradle, which finds ffmpeg from FILMSTRIP_FFMPEG or the PATH."
  }
}

internal val hostFfprobe: String by lazy {
  val ffprobe =
    checkNotNull(System.getProperty("filmstrip.ffprobe")) {
      "filmstrip.ffprobe is not set. Run these tests through Gradle, which finds ffprobe from FILMSTRIP_FFPROBE, " +
        "beside ffmpeg or on the PATH."
    }
  check(File(ffprobe).isFile) { "There is no ffprobe at $ffprobe, so the tests have nothing to read a file with." }
  ffprobe
}

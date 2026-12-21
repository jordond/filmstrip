package dev.jordond.filmstrip.effects.filters

internal val hostFfmpeg: String by lazy {
  checkNotNull(System.getProperty("filmstrip.ffmpeg")) {
    "filmstrip.ffmpeg is not set. Run these tests through Gradle, which finds ffmpeg from FILMSTRIP_FFMPEG or the PATH."
  }
}

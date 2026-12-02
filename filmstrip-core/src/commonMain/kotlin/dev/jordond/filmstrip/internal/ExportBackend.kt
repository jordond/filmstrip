package dev.jordond.filmstrip.internal

internal class ExportBackend(
  val artifact: String,
  val registration: String,
)

internal expect val EXPORT_BACKEND: ExportBackend

internal const val MEDIA3_ARTIFACT: String = "dev.jordond.filmstrip:filmstrip-transform-media3"

internal const val AV_FOUNDATION_ARTIFACT: String = "dev.jordond.filmstrip:filmstrip-transform-avfoundation"

internal const val WEB_CODECS_ARTIFACT: String = "dev.jordond.filmstrip:filmstrip-transform-webcodecs"

internal const val FFMPEG_ARTIFACT: String = "dev.jordond.filmstrip:filmstrip-transform-ffmpeg"

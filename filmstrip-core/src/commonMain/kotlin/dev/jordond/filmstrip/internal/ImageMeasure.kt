package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media.imageMediaInfoOf

internal expect suspend fun measureImage(image: ImageSource): ImageMeasurement

internal sealed interface ImageMeasurement {
  class Measured(
    val size: Size,
    val exifOrientation: Int,
    val format: String,
    val hasAlpha: Boolean,
  ) : ImageMeasurement

  class Unreadable(
    val reason: String = UNREADABLE,
  ) : ImageMeasurement

  class Refused(
    val error: FilmstripError,
  ) : ImageMeasurement
}

internal suspend fun probeImage(source: MediaSource.Image): ProbeResult {
  val measured =
    when (val measurement = measureImage(source.image)) {
      is ImageMeasurement.Measured -> {
        measurement
      }
      is ImageMeasurement.Unreadable -> {
        return ProbeResult.Failure(FilmstripError.SourceUnreadable(source.describe(), measurement.reason))
      }
      is ImageMeasurement.Refused -> {
        return ProbeResult.Failure(measurement.error)
      }
    }

  return ProbeResult.Success(
    imageMediaInfoOf(
      codedSize = measured.size,
      exifOrientation = measured.exifOrientation,
      format = measured.format,
      duration = source.duration,
      hasAlpha = measured.hasAlpha,
    ),
  )
}

internal const val UNREADABLE =
  "The image could not be opened. It is either missing or in a format this target does not decode."

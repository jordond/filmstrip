package dev.jordond.filmstrip.ffmpeg.internal.probe

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.ffmpeg.internal.process.FfmpegVersion
import dev.jordond.filmstrip.internal.undecodableSource as plainUndecodableSource

internal val FFMPEG_VIDEOTOOLBOX_ALPHA_FIX: Int = 9

internal fun ffmpegMissesVideoToolboxAlphaFix(version: FfmpegVersion): Boolean =
  version.major?.let { it < FFMPEG_VIDEOTOOLBOX_ALPHA_FIX } ?: false

internal const val FFMPEG_VIDEOTOOLBOX_ALPHA_LIMIT =
  "ffmpeg before 9.0 cannot decode an HEVC alpha layer from some early VideoToolbox files, so use ffmpeg 9.0 or later."

internal fun undecodableSource(
  source: String,
  layered: Boolean,
  version: FfmpegVersion,
): FilmstripError.SourceUnreadable {
  val plain = plainUndecodableSource(source)
  return if (layered && ffmpegMissesVideoToolboxAlphaFix(version)) {
    FilmstripError.SourceUnreadable(source, "${plain.message} $FFMPEG_VIDEOTOOLBOX_ALPHA_LIMIT")
  } else {
    plain
  }
}

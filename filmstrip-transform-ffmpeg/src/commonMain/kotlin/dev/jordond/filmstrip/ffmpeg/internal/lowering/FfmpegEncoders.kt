package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.media.HdrTransfer

internal class FfmpegEncoder(
  val name: String,
  val isHardwareAccelerated: Boolean,
  val preset: String? = null,
  val probeArguments: List<String> = emptyList(),
  val profile: String? = null,
  val hdrPixelFormat: String? = null,
  val hdrProfile: String? = null,
)

private const val ENCODE_PRESET = "medium"

private val X26X_PROBE = listOf("-preset", "ultrafast")

internal val FFMPEG_ENCODERS: Map<VideoCodec, List<FfmpegEncoder>> =
  mapOf(
    VideoCodec.H264 to
      listOf(
        FfmpegEncoder(
          name = "libx264",
          isHardwareAccelerated = false,
          preset = ENCODE_PRESET,
          probeArguments = X26X_PROBE,
        ),
        FfmpegEncoder(name = "h264_videotoolbox", isHardwareAccelerated = true),
        FfmpegEncoder(name = "libopenh264", isHardwareAccelerated = false, profile = "high"),
      ),
    VideoCodec.Hevc to
      listOf(
        FfmpegEncoder(
          name = "hevc_videotoolbox",
          isHardwareAccelerated = true,
          hdrPixelFormat = "p010le",
          hdrProfile = "main10",
        ),
        FfmpegEncoder(
          name = "libx265",
          isHardwareAccelerated = false,
          preset = ENCODE_PRESET,
          probeArguments = X26X_PROBE,
          hdrPixelFormat = "yuv420p10le",
          hdrProfile = "main10",
        ),
      ),
    VideoCodec.Vp9 to
      listOf(
        FfmpegEncoder(
          name = "libvpx-vp9",
          isHardwareAccelerated = false,
          probeArguments = listOf("-deadline", "realtime", "-cpu-used", "8"),
        ),
      ),
  )

internal val CODEC_LADDER: List<VideoCodec> = listOf(VideoCodec.H264, VideoCodec.Hevc)

internal fun VideoCodec.ffmpegEncoders(): List<FfmpegEncoder> = FFMPEG_ENCODERS[this].orEmpty()

internal fun ffmpegEncoderNamed(name: String): FfmpegEncoder? =
  FFMPEG_ENCODERS.values.firstNotNullOfOrNull { encoders -> encoders.firstOrNull { it.name == name } }

internal fun hdrPixelFormatFor(
  encoderName: String?,
  hdrTransfer: HdrTransfer?,
): String? = hdrTransfer?.let { encoderName?.let(::ffmpegEncoderNamed)?.hdrPixelFormat }

internal fun writtenPixelFormat(hdrPixelFormat: String?): String = hdrPixelFormat ?: "yuv420p"

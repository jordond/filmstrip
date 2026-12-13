package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.encode.OPUS_SAMPLE_RATE

internal class FfmpegEncoder(
  val name: String,
  val isHardwareAccelerated: Boolean,
  val preset: String? = null,
  val probeArguments: List<String> = emptyList(),
  val profile: String? = null,
  val hdrPixelFormat: String? = null,
  val hdrProfile: String? = null,
  val encodeArguments: List<String> = emptyList(),
  val takesMaxrate: Boolean = true,
)

private const val ENCODE_PRESET = "medium"

private val X26X_PROBE = listOf("-preset", "ultrafast")

private val LIBVPX_PROBE = listOf("-deadline", "realtime", "-cpu-used", "8", "-lag-in-frames", "0")

private val SVT_AV1_TAKES_MAXRATE = false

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
          probeArguments = LIBVPX_PROBE,
        ),
      ),
    VideoCodec.Av1 to
      listOf(
        FfmpegEncoder(
          name = "libsvtav1",
          isHardwareAccelerated = false,
          preset = "8",
          probeArguments = listOf("-preset", "12", "-svtav1-params", "lp=1"),
          takesMaxrate = SVT_AV1_TAKES_MAXRATE,
        ),
        FfmpegEncoder(
          name = "libaom-av1",
          isHardwareAccelerated = false,
          probeArguments = listOf("-cpu-used", "8", "-lag-in-frames", "0"),
          encodeArguments = listOf("-cpu-used", "6", "-row-mt", "1"),
        ),
      ),
    VideoCodec.Vp8 to
      listOf(
        FfmpegEncoder(
          name = "libvpx",
          isHardwareAccelerated = false,
          probeArguments = LIBVPX_PROBE,
          encodeArguments = listOf("-deadline", "good", "-cpu-used", "4"),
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

internal class FfmpegAudioEncoder(
  val codec: AudioCodec,
  val name: String,
  val sampleRates: List<Int>,
  val maxChannels: Int,
)

private const val MAX_CHANNELS = 8

private val MP3_SAMPLE_RATES = listOf(32_000, 44_100, 48_000)

private val SAMPLE_RATES = listOf(8_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000, 96_000)

internal val FFMPEG_AUDIO_ENCODERS: List<FfmpegAudioEncoder> =
  listOf(
    FfmpegAudioEncoder(AudioCodec.Aac, "aac", SAMPLE_RATES, MAX_CHANNELS),
    FfmpegAudioEncoder(AudioCodec.Alac, "alac", SAMPLE_RATES, MAX_CHANNELS),
    FfmpegAudioEncoder(AudioCodec.Opus, "libopus", listOf(OPUS_SAMPLE_RATE), MAX_CHANNELS),
    FfmpegAudioEncoder(AudioCodec.Mp3, "libmp3lame", MP3_SAMPLE_RATES, 2),
    FfmpegAudioEncoder(AudioCodec.Flac, "flac", SAMPLE_RATES, MAX_CHANNELS),
    FfmpegAudioEncoder(AudioCodec.Vorbis, "libvorbis", SAMPLE_RATES, MAX_CHANNELS),
  )

internal fun AudioCodec.ffmpegAudioEncoder(): FfmpegAudioEncoder? =
  FFMPEG_AUDIO_ENCODERS.firstOrNull {
    it.codec == this
  }

package dev.jordond.filmstrip.ffmpeg.internal

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.capability.VideoEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.ffmpeg.internal.lowering.FFMPEG_AUDIO_ENCODERS
import dev.jordond.filmstrip.ffmpeg.internal.lowering.FFMPEG_ENCODERS
import dev.jordond.filmstrip.ffmpeg.internal.lowering.FfmpegEncoder
import dev.jordond.filmstrip.ffmpeg.internal.lowering.rateArguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.speedArguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.writtenPixelFormat
import dev.jordond.filmstrip.ffmpeg.internal.process.ProbeAnswer
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.DEFAULT_HDR_LADDER
import dev.jordond.filmstrip.transform.internal.HDR_PROBE_SIZE
import dev.jordond.filmstrip.transform.internal.ProbeOperation
import dev.jordond.filmstrip.transform.internal.RESOLUTION_LADDER
import dev.jordond.filmstrip.transform.internal.smallestAccepted
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.time.Duration

internal suspend fun FfmpegRuntime.measureCapabilities(toolchain: Toolchain): CapabilitiesResult =
  coroutineScope {
    val measured =
      toolchain
        .videoEncoders()
        .map { (codec, encoder) -> async { videoCapability(toolchain, codec, encoder) } }
        .awaitAll()
    val video =
      measured
        .map { answer ->
          when (answer) {
            is ProbeAnswer.Expired -> return@coroutineScope answer.refusal()
            is ProbeAnswer.Answered -> answer.value
          }
        }.filterNotNull()

    val supportsHdrEncoding =
      when (val hdrProbe = video.hdrEncoder()?.let { encodesHdr(toolchain, it) }) {
        null -> false
        is ProbeAnswer.Expired -> return@coroutineScope hdrProbe.refusal()
        is ProbeAnswer.Answered -> hdrProbe.value
      }

    CapabilitiesResult.Success(
      DeviceCapabilities(
        video = video,
        audio = toolchain.audioEncoders(),
        supportsHdrEncoding = supportsHdrEncoding,
        concurrentSessionBudget = null,
      ),
    )
  }

internal fun List<VideoEncoderCapability>.hdrEncoder(): FfmpegEncoder? =
  DEFAULT_HDR_LADDER
    .firstNotNullOfOrNull { codec -> firstOrNull { it.codec == codec } }
    ?.encoderName
    ?.let { name -> FFMPEG_ENCODERS.values.flatten().firstOrNull { it.name == name } }

internal fun Toolchain.videoEncoders(): List<Pair<VideoCodec, FfmpegEncoder>> =
  FFMPEG_ENCODERS.entries
    .flatMap { (codec, encoders) -> encoders.map { codec to it } }
    .filter { (_, encoder) -> hasEncoder(encoder.name) }

internal fun Toolchain.audioEncoders(): List<AudioEncoderCapability> =
  FFMPEG_AUDIO_ENCODERS
    .filter { hasEncoder(it.name) }
    .map { AudioEncoderCapability(it.codec, it.sampleRates, it.maxChannels) }

internal fun capabilityOf(
  codec: VideoCodec,
  encoder: FfmpegEncoder,
  floor: Size,
  ceiling: Size,
): VideoEncoderCapability =
  VideoEncoderCapability(
    codec = codec,
    encoderName = encoder.name,
    maxSize = ceiling,
    minSize = floor,
    maxFrameRate = null,
    maxBitrate = null,
    isHardwareAccelerated = encoder.isHardwareAccelerated,
    sizeAlignment = ENCODER_SIZE_ALIGNMENT,
  )

internal suspend fun FfmpegRuntime.ceilingOf(
  toolchain: Toolchain,
  encoder: FfmpegEncoder,
): ProbeAnswer<Size?> =
  oneCeilingAtATime {
    for (size in RESOLUTION_LADDER) {
      when (val rung = canEncode(toolchain, encoder, size)) {
        is ProbeAnswer.Expired -> return@oneCeilingAtATime rung
        is ProbeAnswer.Answered -> if (rung.value) return@oneCeilingAtATime ProbeAnswer.Answered(size)
      }
    }
    ProbeAnswer.Answered(null)
  }

internal suspend fun FfmpegRuntime.floorOf(
  toolchain: Toolchain,
  encoder: FfmpegEncoder,
): ProbeAnswer<Size?> {
  val floor =
    smallestAccepted { rung ->
      when (
        val answer =
          canEncode(
            toolchain,
            encoder,
            rung,
            settings = encoder.exportSettings(),
            frames = FLOOR_PROBE_FRAMES,
          )
      ) {
        is ProbeAnswer.Expired -> return answer
        is ProbeAnswer.Answered -> answer.value
      }
    }
  return ProbeAnswer.Answered(floor)
}

internal suspend fun FfmpegRuntime.encodesHdr(
  toolchain: Toolchain,
  encoder: FfmpegEncoder,
): ProbeAnswer<Boolean> {
  val pixelFormat = encoder.hdrPixelFormat ?: return ProbeAnswer.Answered(false)
  return canEncode(toolchain, encoder, HDR_PROBE_SIZE, pixelFormat, encoder.hdrProfile)
}

internal suspend fun FfmpegRuntime.canEncode(
  toolchain: Toolchain,
  encoder: FfmpegEncoder,
  size: Size,
  pixelFormat: String? = null,
  profile: String? = null,
  settings: List<String> = encoder.probeArguments,
  frames: Int = 1,
): ProbeAnswer<Boolean> {
  val command =
    buildList {
      add(toolchain.ffmpeg)
      add("-hide_banner")
      add("-loglevel")
      add("error")
      add("-nostdin")
      add("-f")
      add("lavfi")
      add("-i")
      add("color=s=${size.width}x${size.height}:r=$PROBE_FRAME_RATE")
      pixelFormat?.let {
        add("-vf")
        add("format=$it")
      }
      add("-c:v")
      add(encoder.name)
      pixelFormat?.let {
        add("-pix_fmt")
        add(it)
      }
      addAll(settings)
      (profile ?: encoder.profile)?.let {
        add("-profile:v")
        add(it)
      }
      add("-frames:v")
      add(frames.toString())
      add("-f")
      add("null")
      add("-")
    }
  return testEncode(command) { deadline ->
    ProbeAnswer.Expired(ProbeOperation.ENCODER_TEST, deadline, rungExpiredReason(encoder, size, frames, deadline))
  }
}

private fun ProbeAnswer.Expired.refusal(): CapabilitiesResult.Failure = CapabilitiesResult.Failure(timedOut())

private suspend fun FfmpegRuntime.videoCapability(
  toolchain: Toolchain,
  codec: VideoCodec,
  encoder: FfmpegEncoder,
): ProbeAnswer<VideoEncoderCapability?> {
  val ceiling =
    when (val answer = ceilingOf(toolchain, encoder)) {
      is ProbeAnswer.Expired -> return answer
      is ProbeAnswer.Answered -> answer.value ?: return ProbeAnswer.Answered(null)
    }
  val floor =
    when (val answer = floorOf(toolchain, encoder)) {
      is ProbeAnswer.Expired -> return answer
      is ProbeAnswer.Answered -> answer.value ?: return ProbeAnswer.Answered(null)
    }
  return ProbeAnswer.Answered(capabilityOf(codec, encoder, floor, ceiling))
}

private fun rungExpiredReason(
  encoder: FfmpegEncoder,
  size: Size,
  frames: Int,
  deadline: Duration,
): String =
  "Encoding ${if (frames == 1) "one" else frames} ${size.width}x${size.height} test " +
    "${if (frames == 1) "frame" else "frames"} with `${encoder.name}` was still running after $deadline and " +
    "was stopped, so filmstrip could not tell what this build can encode. Asking for the capabilities again measures " +
    "them again."

internal const val ENCODER_SIZE_ALIGNMENT: Int = 2

internal val FLOOR_PROBE_FRAMES: Int = 30

private val FLOOR_PROBE_BITRATE: Long = 1_000_000

private fun FfmpegEncoder.exportSettings(): List<String> =
  listOf("-pix_fmt", writtenPixelFormat(null)) + speedArguments() + rateArguments(this, FLOOR_PROBE_BITRATE)

private val PROBE_FRAME_RATE: Int = 25

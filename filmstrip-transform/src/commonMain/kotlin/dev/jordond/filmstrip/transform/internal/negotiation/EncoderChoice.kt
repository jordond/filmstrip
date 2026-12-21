package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.geometry.frameWithin
import dev.jordond.filmstrip.internal.frameRateOf
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.audioCodecOf
import dev.jordond.filmstrip.media.clipAudioTrackOf
import dev.jordond.filmstrip.media.videoCodecOf
import dev.jordond.filmstrip.transform.internal.encode.resolveAudioBitrate
import dev.jordond.filmstrip.transform.internal.geometry.MeasuredFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import kotlin.math.abs
import kotlin.math.ceil

internal fun resolveVideoCodec(
  spec: ExportSpec,
  device: DeviceCapabilities,
  encodesHdr: Boolean,
  ladder: List<VideoCodec>,
  hdrLadder: List<VideoCodec>,
  sourceCodec: VideoCodec? = null,
  container: Container? = null,
): CodecChoice<VideoCodec>? {
  val requested = spec.videoCodec
  val wanted = if (requested == VideoCodec.MatchSource) sourceCodec else requested
  val ordered =
    when {
      encodesHdr -> hdrLadder
      requested == VideoCodec.Auto || wanted == null -> ladder
      else -> listOf(wanted) + ladder.filterNot { it == wanted }
    }
  val tried =
    when {
      container == null -> ordered
      encodesHdr -> ordered.filter { container.carries(it) }
      else -> (ordered + device.video.map { it.codec }).distinct().filter { container.carries(it) }
    }
  val supported = tried.firstOrNull { codec -> device.video.any { it.codec == codec } } ?: return null
  if (supported == wanted || requested == VideoCodec.Auto || wanted == null) return CodecChoice(supported, null)

  val reason =
    when {
      encodesHdr -> "Keeping the HDR grade needs a 10-bit encoder"
      container != null && !container.carries(wanted) -> "$container does not carry $wanted"
      else -> "This device has no encoder for $wanted"
    }
  val message = "$reason, so $supported is used instead."
  return CodecChoice(
    codec = supported,
    fallback =
      Concession(
        adjustment =
          Adjustment(
            kind = AdjustmentKind.CodecFallback,
            requested = requested.toString(),
            resolved = supported.toString(),
            message = message,
          ),
        strictRefusal = FilmstripError.NoEncoder(requested, message),
      ),
  )
}

internal fun resolveAudioCodec(
  spec: ExportSpec,
  device: DeviceCapabilities,
  silent: Boolean,
  graded: Boolean = false,
  copied: Boolean = false,
  audible: Boolean = true,
  container: String = UNNAMED_CONTAINER,
  carried: (AudioCodec) -> Boolean = { true },
): CodecChoice<AudioCodec> {
  val requested = spec.audioCodec
  if (silent) return CodecChoice(AudioCodec.None, null)
  if (device.audio.isEmpty()) {
    return when {
      graded && device.video.isEmpty() -> CodecChoice(requested, null)
      copied || !audible -> CodecChoice(AudioCodec.None, null)
      else -> audioDropped(requested, NO_ENCODER)
    }
  }
  val usable = device.audio.map { it.codec }.filter { copied || carried(it) }
  if (requested in usable) return CodecChoice(requested, null)
  val fallback =
    usable.firstOrNull() ?: return when {
      audible -> audioDropped(requested, noneCarried(container))
      else -> CodecChoice(AudioCodec.None, null)
    }
  if (requested == AudioCodec.Auto) return CodecChoice(fallback, null)

  val reason =
    if (device.audio.any { it.codec == requested }) {
      "$container does not carry $requested"
    } else {
      "This device has no $requested encoder"
    }
  val message = "$reason, so $fallback is used instead."
  return CodecChoice(
    codec = fallback,
    fallback =
      Concession(
        adjustment =
          Adjustment(
            kind = AdjustmentKind.CodecFallback,
            requested = requested.toString(),
            resolved = fallback.toString(),
            message = message,
          ),
        strictRefusal = strictRefusal(AdjustmentKind.CodecFallback, message),
      ),
  )
}

private fun audioDropped(
  requested: AudioCodec,
  message: String,
): CodecChoice<AudioCodec> =
  CodecChoice(
    codec = AudioCodec.None,
    fallback =
      Concession(
        adjustment =
          Adjustment(
            kind = AdjustmentKind.AudioDropped,
            requested = requested.toString(),
            resolved = AudioCodec.None.toString(),
            message = message,
          ),
        strictRefusal = strictRefusal(AdjustmentKind.AudioDropped, message),
      ),
  )

private fun noneCarried(container: String): String =
  "$container carries no codec this device encodes audio with, so the export is written without audio."

internal fun outputFormatOf(
  ask: Ask,
  framing: Framing,
  grade: Grade,
  encoding: Encoding,
  audio: CodecChoice<AudioCodec>,
  tracks: List<ResolvedTrack>,
  container: Container,
): OutputFormat {
  if (grade.path == ExportPath.Copy) {
    val sourceAudio = clipAudioTrackOf(framing.firstClip, ask.infos.getValue(framing.firstClip.source))
    return OutputFormat(
      size = encoding.outputSize,
      videoCodec = checkNotNull(videoCodecOf(framing.firstVideo.codec.kind)) { COPY_UNNAMEABLE },
      audioCodec =
        sourceAudio?.let {
          checkNotNull(
            audioCodecOf(it.codec.kind),
          ) { COPY_UNNAMEABLE }
        } ?: AudioCodec.None,
      bitrate = null,
      frameRate = encoding.target.frameRate,
      audioFormat = sourceAudio?.let { AudioFormat(sampleRate = it.sampleRate, channelCount = it.channelCount) },
      keyFrameSpacing = null,
      audioBitrate = null,
      container = container,
    )
  }
  val audioEncoder = ask.device.audio.firstOrNull { it.codec == audio.codec }
  val audioFormat = if (audio.codec == AudioCodec.None) null else audioFormat(tracks, audioEncoder)
  val sourceAudio = tracks.flatMap { it.clips }.firstNotNullOfOrNull { it.audioTrack?.track }
  return OutputFormat(
    size = encoding.outputSize,
    videoCodec = encoding.video.codec,
    audioCodec = audio.codec,
    bitrate = encoding.bitrate,
    frameRate = encoding.target.frameRate,
    audioFormat = audioFormat,
    keyFrameSpacing = encoding.keyFrameSpacing,
    audioBitrate = audioFormat?.let { resolveAudioBitrate(ask.spec, audio.codec, it, sourceAudio?.bitrate) },
    container = container,
  )
}

internal fun audioFormat(
  tracks: List<ResolvedTrack>,
  encoder: AudioEncoderCapability?,
): AudioFormat {
  val source =
    tracks
      .flatMap { it.clips }
      .firstNotNullOfOrNull {
        it.audioTrack
          ?.track
          ?.sampleRate
          ?.takeIf { rate -> rate > 0 }
      } ?: DEFAULT_SAMPLE_RATE
  val accepted = encoder?.sampleRates.orEmpty()
  val channels = encoder?.maxChannelCount?.takeIf { it > 0 } ?: CHANNEL_COUNT
  return AudioFormat(
    sampleRate = if (accepted.isEmpty() || source in accepted) source else accepted.minBy { abs(it - source) },
    channelCount = CHANNEL_COUNT.coerceAtMost(channels),
  )
}

internal fun resolveFrameRate(
  spec: ExportSpec,
  sourceRate: FrameRate?,
  maxRate: Int?,
): FrameRate {
  val requested =
    spec.frameRate
      ?: sourceRate?.let { frameRateOf(it.toDouble()) }
      ?: FrameRate.of(DEFAULT_RATE)
  return if (maxRate != null && maxRate > 0 && requested.toDouble() > maxRate) FrameRate.of(maxRate) else requested
}

internal fun resolveHdr(
  mode: HdrMode,
  sourceIsHdr: Boolean,
  gradesAgree: Boolean,
  deviceEncodesHdr: Boolean,
  canToneMap: Boolean,
  copyKeepsHdr: Boolean,
  needsSdr: Boolean = false,
): ResolvedHdr? {
  if (!sourceIsHdr) return ResolvedHdr.Keep

  val canKeep = !needsSdr && gradesAgree && (deviceEncodesHdr || copyKeepsHdr)
  return when (mode) {
    HdrMode.ToneMapToSdr -> {
      if (canToneMap) ResolvedHdr.ToneMap else null
    }
    HdrMode.KeepHdr -> {
      if (canKeep) ResolvedHdr.Keep else null
    }
    HdrMode.Auto -> {
      when {
        canKeep -> ResolvedHdr.Keep
        canToneMap -> ResolvedHdr.ToneMap
        else -> null
      }
    }
  }
}

internal fun MeasuredFrame.fittedTo(
  max: Size?,
  alignment: Int,
): Size {
  val step = alignment.coerceAtLeast(1)
  val within = if (max == null) size else frameWithin(size, max)
  val aspect = aspect.toDouble()
  val widthCap = max?.let { it.width.alignedDown(step).coerceAtLeast(step) }
  val heightCap = max?.let { it.height.alignedDown(step).coerceAtLeast(step) }

  val height = within.height.alignedDown(step).coerceAtLeast(step)
  val width = (height * aspect).nearestMultiple(step).coerceAtLeast(step)
  if (widthCap == null || width <= widthCap) return Size(width, height)

  val ledHeight = (widthCap / aspect).nearestMultiple(step).coerceAtLeast(step)
  return Size(widthCap, minOf(ledHeight, checkNotNull(heightCap)))
}

/**
 * The frame an encoder is handed for this one: inside [ceiling], at or above [floor], and on the alignment.
 *
 * A frame over the ceiling is scaled down the way [fittedTo] does it. A frame with a side under the floor is scaled
 * up by the smallest factor that brings both sides to the floor, so it keeps its shape. The side that reaches the
 * floor first rounds up to the alignment and the other follows the aspect, at or above the floor. It returns null
 * when the lifted frame runs past the ceiling, which is a shape no frame of this encoder holds. A null [floor] lifts
 * nothing.
 */
@InternalFilmstripApi
public fun MeasuredFrame.fittedBetween(
  floor: Size?,
  ceiling: Size?,
  alignment: Int,
): Size? {
  if (floor == null || !size.sitsUnder(floor, ceiling)) return fittedTo(ceiling, alignment)

  val within = if (ceiling == null) size else frameWithin(size, ceiling)
  val step = alignment.coerceAtLeast(1)
  val aspect = aspect.toDouble()
  val widthScale = floor.width.toDouble() / within.width
  val heightScale = floor.height.toDouble() / within.height
  val scale = maxOf(widthScale, heightScale)
  val lifted =
    if (widthScale >= heightScale) {
      val width = maxOf(floor.width, ceil(within.width * scale - LIFT_SLACK).toInt()).alignedUp(step)
      val height = (width / aspect).nearestMultiple(step).coerceAtLeast(step)
      Size(width, if (height < floor.height) floor.height.alignedUp(step) else height)
    } else {
      val height = maxOf(floor.height, ceil(within.height * scale - LIFT_SLACK).toInt()).alignedUp(step)
      val width = (height * aspect).nearestMultiple(step).coerceAtLeast(step)
      Size(if (width < floor.width) floor.width.alignedUp(step) else width, height)
    }
  return lifted.takeUnless { ceiling != null && (it.width > ceiling.width || it.height > ceiling.height) }
}

internal fun Size.sitsUnder(
  floor: Size,
  ceiling: Size?,
): Boolean {
  if (width <= 0 || height <= 0) return false
  val within = if (ceiling == null) this else frameWithin(this, ceiling)
  return within.width < floor.width || within.height < floor.height
}

private fun Int.alignedUp(step: Int): Int = (this + step - 1) / step * step

private fun Int.alignedDown(step: Int): Int = this - this % step

private fun Double.nearestMultiple(step: Int): Int = ceil(this / step - 0.5 - TIE_SLACK).toInt() * step

internal fun tightest(
  first: Size?,
  second: Size?,
): Size? =
  when {
    first == null -> second
    second == null -> first
    else -> Size(minOf(first.width, second.width), minOf(first.height, second.height))
  }

private const val LIFT_SLACK = 1e-6

private const val TIE_SLACK = 1e-4

private const val DEFAULT_RATE = 30
private const val DEFAULT_SAMPLE_RATE = 44_100
private const val CHANNEL_COUNT = 2

private const val NO_ENCODER = "This device has no audio encoder, so the export is written without audio."
private const val UNNAMED_CONTAINER = "This export's container"

private const val COPY_UNNAMEABLE = "A copy was planned over a stream whose codec VideoCodec or AudioCodec cannot name."

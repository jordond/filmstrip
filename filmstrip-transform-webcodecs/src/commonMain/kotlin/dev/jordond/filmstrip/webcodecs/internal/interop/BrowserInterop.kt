@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.interop

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.negotiation.ContainerSupport
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsArray
import kotlin.js.JsBoolean
import kotlin.js.JsNumber
import kotlin.js.JsString
import kotlin.js.Promise

internal expect class JsOptions() {
  fun put(
    key: String,
    value: String,
  ): JsOptions

  fun put(
    key: String,
    value: Int,
  ): JsOptions

  fun put(
    key: String,
    value: Double,
  ): JsOptions

  fun put(
    key: String,
    value: Boolean,
  ): JsOptions

  fun put(
    key: String,
    value: JsAny?,
  ): JsOptions

  fun build(): JsAny
}

internal expect fun jsArrayOf(value: JsAny): JsArray<JsAny>

internal expect fun jsArrayOf(values: List<JsAny>): JsArray<JsAny>

internal expect fun jsCopyWith(
  source: JsAny,
  key: String,
  value: String,
): JsAny

internal expect fun FloatArray.toFloat32Array(): Float32Array

internal expect fun ByteArray.toUint8Array(): Uint8Array

internal expect fun Uint8Array.toByteArray(): ByteArray

internal expect fun hasVideoEncoder(): Boolean

internal expect fun hasAudioEncoder(): Boolean

internal expect fun hasVideoDecoder(): Boolean

internal expect fun openVideoDecoder(config: JsAny): JsAny?

internal expect fun flushVideoDecoder(decoder: JsAny): Promise<JsBoolean>

internal expect fun closeVideoDecoder(decoder: JsAny)

internal expect fun settleWithin(
  promise: Promise<JsAny?>,
  ms: Double,
  onExpire: () -> Unit,
): Promise<JsAny?>

internal expect fun hasAudioDecoder(): Boolean

internal expect fun hasAudioContext(): Boolean

internal expect fun JsNumber.asDouble(): Double

internal expect fun JsString.asString(): String

internal const val HDR_VP9_CODEC: String = "vp09.02.10.10"

internal fun webCodecString(
  codec: VideoCodec,
  size: Size,
  hdr: Boolean = false,
  frameRate: FrameRate = FrameRate.of(AV1_PROBE_RATE),
): String =
  when (codec) {
    VideoCodec.H264, VideoCodec.Hevc -> {
      check(!hdr) { "$codec has no browser encoder for a 10-bit profile" }
      if (codec == VideoCodec.H264) {
        when {
          size.height > HEIGHT_1080 -> "avc1.420033"
          size.height > HEIGHT_720 -> "avc1.420028"
          else -> "avc1.42001F"
        }
      } else {
        when {
          size.height > HEIGHT_1080 -> "hvc1.1.6.L153.B0"
          size.height > HEIGHT_720 -> "hvc1.1.6.L120.B0"
          else -> "hvc1.1.6.L93.B0"
        }
      }
    }
    VideoCodec.Vp9 -> {
      if (hdr) HDR_VP9_CODEC else "vp09.00.10.08"
    }
    VideoCodec.Auto, VideoCodec.MatchSource -> {
      error("$codec is resolved by the planner before this is called")
    }
    VideoCodec.Vp8 -> {
      check(!hdr) { "$codec has no browser encoder for a 10-bit profile" }
      "vp8"
    }
    VideoCodec.Av1 -> {
      check(!hdr) { "$codec has no browser encoder for a 10-bit profile" }
      "av01.0.${av1LevelIndex(size, frameRate).toString().padStart(2, '0')}M.08"
    }
  }

private data class Av1Level(
  val index: Int,
  val maxPicSize: Long,
  val maxHSize: Int,
  val maxVSize: Int,
  val maxDisplayRate: Long,
)

private val AV1_LEVELS =
  listOf(
    Av1Level(0, 147_456, 2_048, 1_152, 4_423_680),
    Av1Level(1, 278_784, 2_816, 1_584, 8_363_520),
    Av1Level(4, 665_856, 4_352, 2_448, 19_975_680),
    Av1Level(5, 1_065_024, 5_504, 3_096, 31_950_720),
    Av1Level(8, 2_359_296, 6_144, 3_456, 70_778_880),
    Av1Level(9, 2_359_296, 6_144, 3_456, 141_557_760),
    Av1Level(12, 8_912_896, 8_192, 4_352, 267_386_880),
    Av1Level(13, 8_912_896, 8_192, 4_352, 534_773_760),
    Av1Level(14, 8_912_896, 8_192, 4_352, 1_069_547_520),
    Av1Level(15, 8_912_896, 8_192, 4_352, 1_069_547_520),
    Av1Level(16, 35_651_584, 16_384, 8_704, 1_069_547_520),
    Av1Level(17, 35_651_584, 16_384, 8_704, 2_139_095_040),
    Av1Level(18, 35_651_584, 16_384, 8_704, 4_278_190_080),
    Av1Level(19, 35_651_584, 16_384, 8_704, 4_278_190_080),
  )

internal fun av1LevelIndex(
  size: Size,
  frameRate: FrameRate,
): Int {
  val picture = size.width.toLong() * size.height
  val rate = picture * frameRate.toDouble()
  val level =
    AV1_LEVELS.firstOrNull {
      picture <= it.maxPicSize &&
        size.width <= it.maxHSize &&
        size.height <= it.maxVSize &&
        rate <= it.maxDisplayRate
    } ?: AV1_LEVELS.last()
  return level.index
}

private const val AV1_PROBE_RATE = 30

internal fun muxCodecKey(codec: VideoCodec): String =
  when (codec) {
    VideoCodec.H264 -> "avc"
    VideoCodec.Hevc -> "hevc"
    VideoCodec.Vp9 -> "vp9"
    VideoCodec.Auto, VideoCodec.MatchSource -> error("$codec is resolved by the planner before this is called")
    VideoCodec.Vp8 -> "vp8"
    VideoCodec.Av1 -> "av1"
  }

internal fun muxAudioCodecKey(codec: AudioCodec): String =
  when (codec) {
    AudioCodec.Aac -> "aac"
    AudioCodec.Opus -> "opus"
    AudioCodec.Auto,
    AudioCodec.Alac,
    AudioCodec.Mp3,
    AudioCodec.Flac,
    AudioCodec.Vorbis,
    AudioCodec.None,
    -> error("$codec has no browser audio encoder")
  }

internal fun outputFormatOf(container: Container): JsAny =
  when (container) {
    Container.Mp4 -> Mp4OutputFormat()
    Container.Mov -> MovOutputFormat()
    Container.WebM -> WebMOutputFormat()
  }

internal fun mimeTypeOf(
  container: Container,
  hasVideo: Boolean,
): String {
  val type = if (hasVideo) "video" else "audio"
  return when (container) {
    Container.Mp4 -> "$type/mp4"
    Container.Mov -> "$type/quicktime"
    Container.WebM -> "$type/webm"
  }
}

internal fun webmLimit(
  container: Container,
  video: VideoCodec?,
  audio: AudioCodec,
  hdr: Boolean,
): String? =
  if (container == Container.WebM && video == VideoCodec.Vp9 && hdr) {
    "mediabunny's WebM muxer drops the HDR color space from VP9 frames, so the browser writes HDR VP9 in MP4 only."
  } else {
    null
  }

internal val BROWSER_CONTAINERS: ContainerSupport =
  ContainerSupport(
    writes = setOf(Container.Mp4, Container.Mov, Container.WebM),
    copies = setOf(Container.Mp4, Container.Mov, Container.WebM),
    limit = ::webmLimit,
  )

private const val HEIGHT_720 = 720
private const val HEIGHT_1080 = 1080

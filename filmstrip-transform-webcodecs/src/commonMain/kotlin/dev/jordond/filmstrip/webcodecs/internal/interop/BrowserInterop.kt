@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.interop

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.geometry.Size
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
    VideoCodec.Vp8, VideoCodec.Av1 -> {
      error("$codec is never the ladder's encode pick, only ever copied across")
    }
  }

internal fun muxCodecKey(codec: VideoCodec): String =
  when (codec) {
    VideoCodec.H264 -> "avc"
    VideoCodec.Hevc -> "hevc"
    VideoCodec.Vp9 -> "vp9"
    VideoCodec.Auto, VideoCodec.MatchSource -> error("$codec is resolved by the planner before this is called")
    VideoCodec.Vp8, VideoCodec.Av1 -> error("$codec is never the ladder's encode pick, only ever copied across")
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

internal fun containerFor(
  video: VideoCodec?,
  audio: AudioCodec = AudioCodec.None,
  hdr: Boolean = false,
): Container =
  when {
    video == null -> if (audio == AudioCodec.Opus) Container.WebM else Container.Mp4
    video == VideoCodec.Vp9 && hdr -> Container.Mp4
    video == VideoCodec.Vp8 || video == VideoCodec.Vp9 || video == VideoCodec.Av1 -> Container.WebM
    else -> Container.Mp4
  }

internal fun webmLimit(
  container: Container,
  video: VideoCodec?,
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
    copies = setOf(Container.Mp4),
    pick = ::containerFor,
    limit = ::webmLimit,
  )

private const val HEIGHT_720 = 720
private const val HEIGHT_1080 = 1080

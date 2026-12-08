@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.capability.VideoEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.awaitCatching
import dev.jordond.filmstrip.transform.internal.HDR_PROBE_SIZE
import dev.jordond.filmstrip.transform.internal.RESOLUTION_LADDER
import dev.jordond.filmstrip.transform.internal.encode.OPUS_SAMPLE_RATE
import dev.jordond.filmstrip.transform.internal.smallestAccepted
import dev.jordond.filmstrip.webcodecs.BROWSER_AAC_ENCODER
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioEncoder
import dev.jordond.filmstrip.webcodecs.internal.interop.HDR_VP9_CODEC
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoEncoder
import dev.jordond.filmstrip.webcodecs.internal.interop.await
import dev.jordond.filmstrip.webcodecs.internal.interop.hasAudioEncoder
import dev.jordond.filmstrip.webcodecs.internal.interop.hasVideoEncoder
import dev.jordond.filmstrip.webcodecs.internal.interop.webCodecString
import kotlin.js.ExperimentalWasmJsInterop

internal class BrowserCapabilities {
  private var cached: DeviceCapabilities? = null

  suspend fun capabilities(): DeviceCapabilities = cached ?: probeCapabilities().also { cached = it }

  private suspend fun probeCapabilities(): DeviceCapabilities {
    if (!hasVideoEncoder()) {
      return DeviceCapabilities(
        video = emptyList(),
        audio = emptyList(),
        supportsHdrEncoding = false,
        concurrentSessionBudget = null,
      )
    }

    val video = SUPPORTED_CODECS.mapNotNull { codec -> probeVideo(codec) }
    val audio =
      if (hasAudioEncoder()) {
        BROWSER_AUDIO_ENCODERS
          .filter { (codec, encoder) -> audioEncoderSupports(codec, encoder.maxChannelCount) }
          .map { it.second }
      } else {
        emptyList()
      }

    return DeviceCapabilities(
      video = video,
      audio = audio,
      supportsHdrEncoding = browserCanRenderFloat() && browserEncodesHdrVp9(),
      concurrentSessionBudget = null,
    )
  }

  private suspend fun probeVideo(codec: VideoCodec): VideoEncoderCapability? {
    val largest =
      RESOLUTION_LADDER.firstOrNull { size -> encoderSupports(webCodecString(codec, size), size) } ?: return null
    val smallest = smallestAccepted { size -> encoderSupports(webCodecString(codec, size), size) } ?: return null
    return VideoEncoderCapability(
      codec = codec,
      encoderName = null,
      maxSize = largest,
      minSize = smallest,
      maxFrameRate = null,
      maxBitrate = null,
      isHardwareAccelerated = null,
      sizeAlignment = SIZE_ALIGNMENT,
    )
  }

  private companion object {
    const val SIZE_ALIGNMENT = 2

    val SUPPORTED_CODECS = listOf(VideoCodec.H264, VideoCodec.Hevc, VideoCodec.Vp9, VideoCodec.Av1, VideoCodec.Vp8)
  }
}

internal val BROWSER_AUDIO_ENCODERS: List<Pair<String, AudioEncoderCapability>>
  get() = listOf("mp4a.40.2" to BROWSER_AAC_ENCODER, "opus" to BROWSER_OPUS_ENCODER)

internal suspend fun audioEncoderSupports(
  codec: String,
  channelCount: Int,
): Boolean =
  awaitCatching {
    AudioEncoder
      .isConfigSupported(
        JsOptions()
          .put("codec", codec)
          .put("sampleRate", PROBE_SAMPLE_RATE)
          .put("numberOfChannels", channelCount)
          .put("bitrate", PROBE_AUDIO_BITRATE)
          .build(),
      ).await()
      .supported
  }.getOrDefault(false)

internal val BROWSER_OPUS_ENCODER: AudioEncoderCapability =
  AudioEncoderCapability(codec = AudioCodec.Opus, sampleRates = listOf(OPUS_SAMPLE_RATE), maxChannelCount = 2)

internal suspend fun encoderSupports(
  codec: String,
  size: Size,
): Boolean =
  awaitCatching {
    VideoEncoder
      .isConfigSupported(
        JsOptions()
          .put("codec", codec)
          .put("width", size.width)
          .put("height", size.height)
          .put("bitrate", PROBE_BITRATE)
          .put("framerate", PROBE_FRAME_RATE)
          .build(),
      ).await()
      .supported
  }.getOrDefault(false)

internal suspend fun browserEncodesHdrVp9(): Boolean = encoderSupports(HDR_VP9_CODEC, HDR_PROBE_SIZE)

private const val PROBE_BITRATE = 8_000_000
private const val PROBE_SAMPLE_RATE = 48_000
private const val PROBE_AUDIO_BITRATE = 128_000
private const val PROBE_FRAME_RATE = 30

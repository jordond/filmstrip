package dev.jordond.filmstrip.media3.internal

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.GLES20
import android.os.Build
import androidx.media3.common.util.GlUtil
import androidx.media3.transformer.EncoderUtil
import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.capability.VideoEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effect.RenderFeature
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.transform.internal.encode.OPUS_SAMPLE_RATE
import kotlin.concurrent.thread

internal fun encoderCapabilities(): DeviceCapabilities {
  val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos

  return DeviceCapabilities(
    video = VIDEO_MIME_TYPES.flatMap { (codec, mime) -> codecs.videoCapabilities(codec, mime) },
    audio = AUDIO_MIME_TYPES.mapNotNull { (codec, mime) -> codecs.audioCapability(codec, mime) },
    supportsHdrEncoding = codecs.anyHdrEncoder(),
    concurrentSessionBudget = null,
  )
}

internal fun DeviceCapabilities.keepingGradeOnly(
  sdkInt: Int,
  yuvTarget: () -> Boolean?,
): DeviceCapabilities =
  DeviceCapabilities(
    video = video,
    audio = audio,
    supportsHdrEncoding = supportsHdrEncoding && hdrDrawLimit(sdkInt, yuvTarget) == null,
    concurrentSessionBudget = concurrentSessionBudget,
  )

internal fun hdrDrawLimit(
  sdkInt: Int,
  yuvTarget: () -> Boolean? = ::deviceDrawsYuvTarget,
): String? =
  when {
    sdkInt < Build.VERSION_CODES.Q -> {
      "media3 decodes no HDR source below API 29 and this device runs API $sdkInt, so the grade can be neither tone " +
        "mapped nor re-encoded. Export a copy that keeps the grade, or run on API 29 or later."
    }
    yuvTarget() == false -> {
      "media3 draws an HDR source through the EXT_YUV_target extension of OpenGL ES 3 and this device offers no such " +
        "extension, so the grade can be neither tone mapped nor re-encoded. Export a copy that keeps the grade."
    }
    else -> {
      null
    }
  }

private val deviceYuvTarget = YuvTargetProbe(probe = ::probeYuvTarget)

internal fun deviceDrawsYuvTarget(): Boolean? = deviceYuvTarget.ask()

internal class YuvTargetProbe(
  private val attempts: Int = PROBE_ATTEMPTS,
  private val probe: () -> Boolean?,
) {
  private var answer: Boolean? = null
  private var asked = 0

  @Synchronized
  fun ask(): Boolean? {
    answer?.let { return it }
    if (asked >= attempts) return null
    asked++
    return probe().also { answer = it }
  }
}

private fun probeYuvTarget(): Boolean? {
  var answer: Boolean? = null
  var failure: Throwable? = null
  val probe =
    thread(name = PROBE_THREAD) {
      failure = runCatching { answer = yuvTargetOnProbeThread() }.exceptionOrNull()
    }
  probe.join()
  failure?.let { throw it }
  return answer
}

private fun yuvTargetOnProbeThread(): Boolean? {
  openEightBitContextOnce()
  return PROBE_CONFIGS.firstNotNullOfOrNull { config ->
    try {
      val display = GlUtil.getDefaultEglDisplay()
      val context = GlUtil.createEglContext(EGL14.EGL_NO_CONTEXT, display, OPEN_GL_ES_3, config)
      try {
        GlUtil.createFocusedPlaceholderEglSurface(context, display)
        GLES20.glGetString(GLES20.GL_EXTENSIONS)?.contains(YUV_TARGET_EXTENSION)
      } finally {
        GlUtil.destroyEglContext(display, context)
      }
    } catch (unavailable: GlUtil.GlException) {
      null
    }
  }
}

private fun openEightBitContextOnce() {
  try {
    val display = GlUtil.getDefaultEglDisplay()
    val context =
      GlUtil.createEglContext(
        EGL14.EGL_NO_CONTEXT,
        display,
        OPEN_GL_ES_3,
        GlUtil.EGL_CONFIG_ATTRIBUTES_RGBA_8888,
      )
    try {
      GlUtil.createFocusedPlaceholderEglSurface(context, display)
    } finally {
      GlUtil.destroyEglContext(display, context)
    }
  } catch (unavailable: GlUtil.GlException) {
    return
  }
}

private val PROBE_CONFIGS = listOf(GlUtil.EGL_CONFIG_ATTRIBUTES_RGBA_1010102, GlUtil.EGL_CONFIG_ATTRIBUTES_RGBA_8888)

private const val PROBE_THREAD = "filmstrip-yuv-target-probe"
private const val PROBE_ATTEMPTS = 3
private const val OPEN_GL_ES_3 = 3
private const val YUV_TARGET_EXTENSION = "GL_EXT_YUV_target"

internal fun media3RenderCapabilities(
  hdr: Boolean,
  maxTextureSide: Int = media3MaxTextureSide(),
): RenderCapabilities =
  RenderCapabilities(
    api = RenderApi.OpenGlEs,
    supportsFragmentShader = true,
    supportsComputeShader = false,
    supportsHdr = hdr,
    colorSpaces = setOf(ColorSpace.Bt709, ColorSpace.Bt601, ColorSpace.Bt2020),
    maxTextureSize = maxTextureSide,
    features =
      buildSet {
        add(RenderFeature.MultipassRender)
        add(RenderFeature.ExternalTexture)
        add(RenderFeature.TextRendering)
        add(RenderFeature.HdrToneMapping)
        add(RenderFeature.MotionBlur)
      },
  )

private fun Array<MediaCodecInfo>.videoCapabilities(
  codec: VideoCodec,
  mime: String,
): List<VideoEncoderCapability> =
  encodersFor(mime).sortedByDescending { it.isHardwareFor(mime) }.mapNotNull { info ->
    val video = info.getCapabilitiesForType(mime).videoCapabilities ?: return@mapNotNull null
    val alignment = maxOf(video.widthAlignment, video.heightAlignment)

    VideoEncoderCapability(
      codec = codec,
      encoderName = null,
      maxSize = Size(video.supportedWidths.upper, video.supportedHeights.upper),
      minSize = encoderFloor(video.supportedWidths.lower, video.supportedHeights.lower, alignment),
      maxFrameRate = video.supportedFrameRates.upper,
      maxBitrate = Bitrate(video.bitrateRange.upper.toLong()),
      isHardwareAccelerated = info.isHardwareFor(mime),
      sizeAlignment = alignment,
    )
  }

internal fun encoderFloor(
  lowerWidth: Int,
  lowerHeight: Int,
  alignment: Int,
): Size {
  val step = alignment.coerceAtLeast(1)
  return Size(
    ((lowerWidth + step - 1) / step * step).coerceAtLeast(step),
    ((lowerHeight + step - 1) / step * step).coerceAtLeast(step),
  )
}

private fun MediaCodecInfo.isHardwareFor(mime: String): Boolean = EncoderUtil.isHardwareAccelerated(this, mime)

private fun Array<MediaCodecInfo>.audioCapability(
  codec: AudioCodec,
  mime: String,
): AudioEncoderCapability? {
  val info = encoderFor(mime) ?: return null
  val audio = info.getCapabilitiesForType(mime).audioCapabilities ?: return null

  val supported = audio.supportedSampleRates?.toList() ?: emptyList()
  val rates =
    if (codec == AudioCodec.Opus) {
      val holds = OPUS_SAMPLE_RATE in supported || audio.supportedSampleRateRanges.any { OPUS_SAMPLE_RATE in it }
      if (holds) listOf(OPUS_SAMPLE_RATE) else return null
    } else {
      supported
    }

  return AudioEncoderCapability(
    codec = codec,
    sampleRates = rates,
    maxChannelCount = audio.maxInputChannelCount,
  )
}

private fun Array<MediaCodecInfo>.encoderFor(mime: String): MediaCodecInfo? =
  firstOrNull { info ->
    info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
  }

private fun Array<MediaCodecInfo>.encodersFor(mime: String): List<MediaCodecInfo> =
  filter { info ->
    info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
  }

private fun Array<MediaCodecInfo>.anyHdrEncoder(): Boolean =
  any { info ->
    info.isEncoder &&
      info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true) } &&
      info
        .getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC)
        .profileLevels
        .any { it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 }
  }

private val VIDEO_MIME_TYPES =
  listOf(
    VideoCodec.H264 to MediaFormat.MIMETYPE_VIDEO_AVC,
    VideoCodec.Hevc to MediaFormat.MIMETYPE_VIDEO_HEVC,
    VideoCodec.Vp9 to MediaFormat.MIMETYPE_VIDEO_VP9,
    VideoCodec.Vp8 to MediaFormat.MIMETYPE_VIDEO_VP8,
  )

private val AUDIO_MIME_TYPES =
  listOf(
    AudioCodec.Aac to MediaFormat.MIMETYPE_AUDIO_AAC,
    AudioCodec.Opus to MediaFormat.MIMETYPE_AUDIO_OPUS,
  )

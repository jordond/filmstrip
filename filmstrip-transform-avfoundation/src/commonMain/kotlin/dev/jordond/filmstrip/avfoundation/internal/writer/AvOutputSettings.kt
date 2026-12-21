package dev.jordond.filmstrip.avfoundation.internal.writer

import dev.jordond.filmstrip.avfoundation.internal.interop.PIXEL_FORMAT_KEY
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.media.HdrTransfer
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.AVAudioBitRateStrategy_Constant
import platform.AVFAudio.AVEncoderBitDepthHintKey
import platform.AVFAudio.AVEncoderBitRateKey
import platform.AVFAudio.AVEncoderBitRateStrategyKey
import platform.AVFAudio.AVFormatIDKey
import platform.AVFAudio.AVLinearPCMBitDepthKey
import platform.AVFAudio.AVLinearPCMIsBigEndianKey
import platform.AVFAudio.AVLinearPCMIsFloatKey
import platform.AVFAudio.AVLinearPCMIsNonInterleavedKey
import platform.AVFAudio.AVNumberOfChannelsKey
import platform.AVFAudio.AVSampleRateKey
import platform.AVFoundation.AVFileTypeMPEG4
import platform.AVFoundation.AVFileTypeQuickTimeMovie
import platform.AVFoundation.AVOutputSettingsAssistant
import platform.AVFoundation.AVOutputSettingsPreset1280x720
import platform.AVFoundation.AVOutputSettingsPreset1920x1080
import platform.AVFoundation.AVOutputSettingsPreset3840x2160
import platform.AVFoundation.AVOutputSettingsPreset640x480
import platform.AVFoundation.AVOutputSettingsPreset960x540
import platform.AVFoundation.AVOutputSettingsPresetHEVC1920x1080
import platform.AVFoundation.AVOutputSettingsPresetHEVC3840x2160
import platform.AVFoundation.AVVideoAverageBitRateKey
import platform.AVFoundation.AVVideoCodecKey
import platform.AVFoundation.AVVideoCodecTypeH264
import platform.AVFoundation.AVVideoCodecTypeHEVC
import platform.AVFoundation.AVVideoColorPrimariesKey
import platform.AVFoundation.AVVideoColorPrimaries_ITU_R_2020
import platform.AVFoundation.AVVideoColorPrimaries_ITU_R_709_2
import platform.AVFoundation.AVVideoColorPropertiesKey
import platform.AVFoundation.AVVideoCompressionPropertiesKey
import platform.AVFoundation.AVVideoExpectedSourceFrameRateKey
import platform.AVFoundation.AVVideoHeightKey
import platform.AVFoundation.AVVideoMaxKeyFrameIntervalKey
import platform.AVFoundation.AVVideoProfileLevelKey
import platform.AVFoundation.AVVideoTransferFunctionKey
import platform.AVFoundation.AVVideoTransferFunction_ITU_R_2100_HLG
import platform.AVFoundation.AVVideoTransferFunction_ITU_R_709_2
import platform.AVFoundation.AVVideoTransferFunction_SMPTE_ST_2084_PQ
import platform.AVFoundation.AVVideoWidthKey
import platform.AVFoundation.AVVideoYCbCrMatrixKey
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_2020
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_709_2
import platform.AVFoundation.setSourceVideoFormat
import platform.CoreAudioTypes.kAudioFormatAppleLossless
import platform.CoreAudioTypes.kAudioFormatFLAC
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.CoreAudioTypes.kAudioFormatMPEG4AAC
import platform.CoreAudioTypes.kAudioFormatOpus
import platform.CoreMedia.CMVideoFormatDescriptionRef
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.CoreVideo.kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange

@OptIn(ExperimentalForeignApi::class)
internal fun videoWriterSettings(
  output: OutputFormat,
  encodesHdr: Boolean,
  transfer: HdrTransfer?,
  sourceFormat: CMVideoFormatDescriptionRef?,
): Map<Any?, Any?> {
  val seed = assistantSettings(output, sourceFormat)
  val compression =
    (seed[AVVideoCompressionPropertiesKey] as? Map<*, *>).orEmptyMap() +
      buildMap {
        put(
          AVVideoAverageBitRateKey,
          checkNotNull(output.bitrate) { "The planner settles a bitrate on every transcode." }.bitsPerSecond,
        )
        put(AVVideoExpectedSourceFrameRateKey, output.frameRate.toDouble())
        output.keyFrameSpacing?.let { put(AVVideoMaxKeyFrameIntervalKey, it) }
        if (encodesHdr) put(AVVideoProfileLevelKey, HEVC_MAIN_10)
      }

  return seed +
    mapOf(
      AVVideoCodecKey to output.videoCodec.toAvCodecType(),
      AVVideoWidthKey to output.size.width,
      AVVideoHeightKey to output.size.height,
      AVVideoCompressionPropertiesKey to compression,
      AVVideoColorPropertiesKey to colorProperties(encodesHdr, transfer),
    )
}

internal fun audioWriterSettings(output: OutputFormat): Map<Any?, Any?>? {
  if (output.audioCodec == AudioCodec.None) return null
  val format = output.audioFormat ?: return null
  val base =
    mapOf(
      AVSampleRateKey to format.sampleRate.toDouble(),
      AVNumberOfChannelsKey to format.channelCount,
    )

  return when (output.audioCodec) {
    AudioCodec.Aac -> base + (AVFormatIDKey to kAudioFormatMPEG4AAC) + constantBitrate(output)
    AudioCodec.Opus -> base + (AVFormatIDKey to kAudioFormatOpus) + constantBitrate(output)
    AudioCodec.Alac -> base + (AVFormatIDKey to kAudioFormatAppleLossless) + (AVEncoderBitDepthHintKey to PCM_BIT_DEPTH)
    AudioCodec.Flac -> base + (AVFormatIDKey to kAudioFormatFLAC)
    else -> error("AudioToolbox has no encoder for ${output.audioCodec}.")
  }
}

private fun constantBitrate(output: OutputFormat): Map<Any?, Any?> =
  mapOf(
    AVEncoderBitRateKey to
      checkNotNull(output.audioBitrate) { "The planner settles a bitrate on ${output.audioCodec}." }.bitsPerSecond,
    AVEncoderBitRateStrategyKey to AVAudioBitRateStrategy_Constant,
  )

internal fun pcmReaderSettings(output: OutputFormat): Map<Any?, Any?> {
  val format = pcmReaderFormat(output)

  return mapOf(
    AVFormatIDKey to kAudioFormatLinearPCM,
    AVSampleRateKey to format.sampleRate.toDouble(),
    AVNumberOfChannelsKey to format.channelCount,
    AVLinearPCMBitDepthKey to PCM_BIT_DEPTH,
    AVLinearPCMIsFloatKey to false,
    AVLinearPCMIsBigEndianKey to false,
    AVLinearPCMIsNonInterleavedKey to false,
  )
}

internal fun pcmReaderFormat(output: OutputFormat): AudioFormat =
  output.audioFormat ?: AudioFormat(DEFAULT_SAMPLE_RATE, MAX_CHANNELS)

internal fun videoReaderSettings(encodesHdr: Boolean): Map<Any?, Any?> {
  val format = if (encodesHdr) kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange else kCVPixelFormatType_32BGRA
  return mapOf(PIXEL_FORMAT_KEY to format.toInt())
}

internal fun VideoCodec.toAvCodecType(): String =
  when (this) {
    VideoCodec.H264 -> {
      checkNotNull(AVVideoCodecTypeH264)
    }
    VideoCodec.Hevc -> {
      checkNotNull(AVVideoCodecTypeHEVC)
    }
    VideoCodec.Auto, VideoCodec.MatchSource, VideoCodec.Vp9, VideoCodec.Vp8, VideoCodec.Av1 -> {
      error(
        "AVFoundation has no encoder for $this.",
      )
    }
  }

@OptIn(ExperimentalForeignApi::class)
private fun assistantSettings(
  output: OutputFormat,
  sourceFormat: CMVideoFormatDescriptionRef?,
): Map<Any?, Any?> {
  val assistant =
    AVOutputSettingsAssistant.outputSettingsAssistantWithPreset(output.preset())
      ?: return emptyMap()
  if (sourceFormat != null) assistant.setSourceVideoFormat(sourceFormat)

  return assistant.videoSettings.orEmptyMap()
}

private fun OutputFormat.preset(): String? {
  val side = maxOf(size.width, size.height)
  val hevc = videoCodec == VideoCodec.Hevc

  return when {
    hevc && side > FULL_HD_SIDE -> AVOutputSettingsPresetHEVC3840x2160
    hevc -> AVOutputSettingsPresetHEVC1920x1080
    side > FULL_HD_SIDE -> AVOutputSettingsPreset3840x2160
    side > HD_SIDE -> AVOutputSettingsPreset1920x1080
    side > QHD_SIDE -> AVOutputSettingsPreset1280x720
    side > SD_SIDE -> AVOutputSettingsPreset960x540
    else -> AVOutputSettingsPreset640x480
  }
}

private fun colorProperties(
  encodesHdr: Boolean,
  transfer: HdrTransfer?,
): Map<Any?, Any?> =
  if (encodesHdr) {
    mapOf(
      AVVideoColorPrimariesKey to AVVideoColorPrimaries_ITU_R_2020,
      AVVideoTransferFunctionKey to
        if (transfer == HdrTransfer.Pq) {
          AVVideoTransferFunction_SMPTE_ST_2084_PQ
        } else {
          AVVideoTransferFunction_ITU_R_2100_HLG
        },
      AVVideoYCbCrMatrixKey to AVVideoYCbCrMatrix_ITU_R_2020,
    )
  } else {
    mapOf(
      AVVideoColorPrimariesKey to AVVideoColorPrimaries_ITU_R_709_2,
      AVVideoTransferFunctionKey to AVVideoTransferFunction_ITU_R_709_2,
      AVVideoYCbCrMatrixKey to AVVideoYCbCrMatrix_ITU_R_709_2,
    )
  }

@Suppress("UNCHECKED_CAST")
private fun Map<*, *>?.orEmptyMap(): Map<Any?, Any?> = this as? Map<Any?, Any?> ?: emptyMap()

private const val DEFAULT_SAMPLE_RATE = 44_100
private const val PCM_BIT_DEPTH = 16

private const val FULL_HD_SIDE = 1_920
private const val HD_SIDE = 1_280
private const val QHD_SIDE = 960
private const val SD_SIDE = 640

private const val HEVC_MAIN_10 = "HEVC_Main10_AutoLevel"

internal fun refusesFallbackEncode(
  path: ExportPath,
  canCopy: Boolean,
  transfer: HdrTransfer?,
): Boolean = path == ExportPath.Copy && !canCopy && transfer != null

internal val Container.fileType: String?
  get() =
    when (this) {
      Container.Mp4 -> AVFileTypeMPEG4
      Container.Mov -> AVFileTypeQuickTimeMovie
      Container.WebM -> error("AVAssetWriter writes no WebM.")
    }

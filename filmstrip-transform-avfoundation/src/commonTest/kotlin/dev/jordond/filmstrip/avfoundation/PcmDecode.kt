package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.internal.copyFormatDescription
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.AVFAudio.AVFormatIDKey
import platform.AVFAudio.AVLinearPCMBitDepthKey
import platform.AVFAudio.AVLinearPCMIsBigEndianKey
import platform.AVFAudio.AVLinearPCMIsFloatKey
import platform.AVFAudio.AVLinearPCMIsNonInterleavedKey
import platform.AVFAudio.AVNumberOfChannelsKey
import platform.AVFAudio.AVSampleRateKey
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderTrackOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.tracksWithMediaType
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMBlockBufferCopyDataBytes
import platform.CoreMedia.CMBlockBufferGetDataLength
import platform.CoreMedia.CMFormatDescriptionGetMediaSubType
import platform.CoreMedia.CMSampleBufferGetDataBuffer
import platform.Foundation.NSURL

@OptIn(ExperimentalForeignApi::class)
internal fun audioTrackOf(path: String): AVAssetTrack =
  AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null).tracksWithMediaType(AVMediaTypeAudio).firstOrNull()
    as? AVAssetTrack ?: error("$path carries no audio track")

@OptIn(ExperimentalForeignApi::class)
internal fun audioFormatIdOf(path: String): UInt {
  val description = audioTrackOf(path).copyFormatDescription() ?: error("$path has no format")
  try {
    return CMFormatDescriptionGetMediaSubType(description)
  } finally {
    CFRelease(description)
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun pcm16Of(
  path: String,
  sampleRate: Int,
  channelCount: Int,
): ShortArray {
  val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
  val output =
    AVAssetReaderTrackOutput(
      track = asset.tracksWithMediaType(AVMediaTypeAudio).first() as AVAssetTrack,
      outputSettings =
        mapOf(
          AVFormatIDKey to kAudioFormatLinearPCM,
          AVSampleRateKey to sampleRate.toDouble(),
          AVNumberOfChannelsKey to channelCount,
          AVLinearPCMBitDepthKey to 16,
          AVLinearPCMIsFloatKey to false,
          AVLinearPCMIsBigEndianKey to false,
          AVLinearPCMIsNonInterleavedKey to false,
        ),
    )
  val reader = AVAssetReader.assetReaderWithAsset(asset, error = null) ?: error("no reader for $path")
  reader.addOutput(output)
  if (!reader.startReading()) error("the reader refused to start: ${reader.error?.localizedDescription}")

  val chunks = mutableListOf<ShortArray>()
  try {
    while (true) {
      val buffer = output.copyNextSampleBuffer() ?: break
      try {
        val block = CMSampleBufferGetDataBuffer(buffer) ?: continue
        val bytes = CMBlockBufferGetDataLength(block).toInt()
        if (bytes == 0) continue
        val chunk = ShortArray(bytes / 2)
        chunk.usePinned { pinned ->
          val status = CMBlockBufferCopyDataBytes(block, 0u, bytes.toULong(), pinned.addressOf(0))
          if (status != 0) error("could not copy $bytes bytes out of $path, status $status")
        }
        chunks += chunk
      } finally {
        CFRelease(buffer)
      }
    }
  } finally {
    reader.cancelReading()
  }
  return ShortArray(chunks.sumOf { it.size }).also { all ->
    var at = 0
    chunks.forEach { it.copyInto(all, at).also { _ -> at += it.size } }
  }
}

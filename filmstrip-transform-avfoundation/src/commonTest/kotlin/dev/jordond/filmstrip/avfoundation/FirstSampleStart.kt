package dev.jordond.filmstrip.avfoundation

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import platform.AVFAudio.AVFormatIDKey
import platform.AVFAudio.AVLinearPCMBitDepthKey
import platform.AVFAudio.AVLinearPCMIsBigEndianKey
import platform.AVFAudio.AVLinearPCMIsFloatKey
import platform.AVFAudio.AVLinearPCMIsNonInterleavedKey
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderTrackOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAssetTrackSegment
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.segments
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMSampleBufferGetPresentationTimeStamp
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreVideo.kCVPixelFormatType_32BGRA

internal fun decodedSettings(isVideo: Boolean): Map<Any?, Any?> =
  if (isVideo) {
    mapOf("PixelFormatType" to kCVPixelFormatType_32BGRA.toInt())
  } else {
    mapOf(
      AVFormatIDKey to kAudioFormatLinearPCM,
      AVLinearPCMBitDepthKey to 16,
      AVLinearPCMIsFloatKey to false,
      AVLinearPCMIsBigEndianKey to false,
      AVLinearPCMIsNonInterleavedKey to false,
    )
  }

@OptIn(ExperimentalForeignApi::class)
internal fun firstSampleStartOf(
  asset: AVURLAsset,
  track: AVAssetTrack,
  isVideo: Boolean,
): Double? {
  val reader = AVAssetReader.assetReaderWithAsset(asset, error = null) ?: return null
  val output = AVAssetReaderTrackOutput(track = track, outputSettings = decodedSettings(isVideo))
  reader.addOutput(output)
  if (!reader.startReading()) return null
  val buffer = output.copyNextSampleBuffer() ?: return null
  val start = CMTimeGetSeconds(CMSampleBufferGetPresentationTimeStamp(buffer))
  CFRelease(buffer)
  reader.cancelReading()
  return start + segmentStartOf(track)
}

@OptIn(ExperimentalForeignApi::class)
private fun segmentStartOf(track: AVAssetTrack): Double {
  val first = track.segments.map { it as AVAssetTrackSegment }.firstOrNull { !it.empty } ?: return 0.0
  return first.timeMapping.useContents { CMTimeGetSeconds(target.start.readValue()) }
}

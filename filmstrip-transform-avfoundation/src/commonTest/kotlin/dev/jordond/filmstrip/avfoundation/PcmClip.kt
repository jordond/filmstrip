package dev.jordond.filmstrip.avfoundation

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.set
import platform.AVFAudio.AVAudioFile
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVFormatIDKey
import platform.AVFAudio.AVLinearPCMBitDepthKey
import platform.AVFAudio.AVLinearPCMIsBigEndianKey
import platform.AVFAudio.AVLinearPCMIsFloatKey
import platform.AVFAudio.AVLinearPCMIsNonInterleaved
import platform.AVFAudio.AVNumberOfChannelsKey
import platform.AVFAudio.AVSampleRateKey
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import kotlin.math.PI
import kotlin.math.sin
import kotlin.time.Duration
import kotlin.time.DurationUnit

@OptIn(ExperimentalForeignApi::class)
internal fun writePcmClip(
  path: String,
  length: Duration,
  sampleRate: Int = PCM_SAMPLE_RATE,
  phaseAt: (seconds: Double) -> Double,
) {
  NSFileManager.defaultManager.removeItemAtPath(path, error = null)
  val settings =
    mapOf<Any?, Any?>(
      AVFormatIDKey to kAudioFormatLinearPCM,
      AVSampleRateKey to sampleRate.toDouble(),
      AVNumberOfChannelsKey to 1,
      AVLinearPCMBitDepthKey to PCM_BIT_DEPTH,
      AVLinearPCMIsFloatKey to true,
      AVLinearPCMIsBigEndianKey to false,
      AVLinearPCMIsNonInterleaved to false,
    )
  val file = checkNotNull(AVAudioFile(forWriting = NSURL.fileURLWithPath(path), settings = settings, error = null))
  val format = AVAudioFormat(standardFormatWithSampleRate = sampleRate.toDouble(), channels = 1u)
  val frames = (length.toDouble(DurationUnit.SECONDS) * sampleRate).toInt()
  val buffer = checkNotNull(AVAudioPCMBuffer(pCMFormat = format, frameCapacity = frames.toUInt()))
  val plane = checkNotNull(buffer.floatChannelData?.get(0))
  for (index in 0 until frames) {
    plane[index] = (PCM_AMPLITUDE * sin(2 * PI * phaseAt(index.toDouble() / sampleRate))).toFloat()
  }
  buffer.frameLength = frames.toUInt()
  check(file.writeFromBuffer(buffer, error = null)) { "$path refused its samples" }
  file.close()
}

internal const val PCM_SAMPLE_RATE = 48_000
internal const val PCM_AMPLITUDE = 0.5

private const val PCM_BIT_DEPTH = 32

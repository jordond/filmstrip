package dev.jordond.filmstrip.avfoundation.internal.writer

import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import platform.AudioToolbox.AudioConverterDispose
import platform.AudioToolbox.AudioConverterNew
import platform.AudioToolbox.AudioConverterRefVar
import platform.AudioToolbox.AudioFormatGetProperty
import platform.AudioToolbox.AudioFormatGetPropertyInfo
import platform.AudioToolbox.kAudioFormatProperty_AvailableEncodeSampleRates
import platform.AudioToolbox.kAudioFormatProperty_EncodeFormatIDs
import platform.CoreAudioTypes.AudioStreamBasicDescription
import platform.CoreAudioTypes.AudioValueRange
import platform.CoreAudioTypes.kAudioFormatAppleLossless
import platform.CoreAudioTypes.kAudioFormatFLAC
import platform.CoreAudioTypes.kAudioFormatFlagIsPacked
import platform.CoreAudioTypes.kAudioFormatFlagIsSignedInteger
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.CoreAudioTypes.kAudioFormatMPEG4AAC
import platform.CoreAudioTypes.kAudioFormatOpus

@OptIn(ExperimentalForeignApi::class)
internal fun probedAudioEncoders(): List<AudioEncoderCapability> {
  val listed = encodeFormatIds().mapNotNull(::audioCodecOf).toSet()

  return PROBED_ORDER.filter { it in listed }.mapNotNull { codec ->
    val rates = encodeSampleRates(formatIdOf(codec))
    rates.firstOrNull { opensConverter(formatIdOf(codec), it) }?.let {
      AudioEncoderCapability(codec = codec, sampleRates = rates, maxChannelCount = MAX_CHANNELS)
    }
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun encodeFormatIds(): List<UInt> =
  memScoped {
    val size = alloc<UIntVar>()
    if (AudioFormatGetPropertyInfo(kAudioFormatProperty_EncodeFormatIDs, 0u, null, size.ptr) != 0) {
      return emptyList()
    }
    val count = size.value.toInt() / UInt.SIZE_BYTES
    val ids = allocArray<UIntVar>(count)
    if (AudioFormatGetProperty(kAudioFormatProperty_EncodeFormatIDs, 0u, null, size.ptr, ids) != 0) {
      return emptyList()
    }
    List(count) { ids[it] }
  }

internal fun audioCodecOf(formatId: UInt): AudioCodec? =
  when (formatId) {
    kAudioFormatMPEG4AAC -> AudioCodec.Aac
    kAudioFormatAppleLossless -> AudioCodec.Alac
    kAudioFormatOpus -> AudioCodec.Opus
    kAudioFormatFLAC -> AudioCodec.Flac
    else -> null
  }

private fun formatIdOf(codec: AudioCodec): UInt =
  when (codec) {
    AudioCodec.Aac -> kAudioFormatMPEG4AAC
    AudioCodec.Alac -> kAudioFormatAppleLossless
    AudioCodec.Opus -> kAudioFormatOpus
    AudioCodec.Flac -> kAudioFormatFLAC
    else -> error("$codec has no AudioToolbox encoder.")
  }

@OptIn(ExperimentalForeignApi::class)
private fun encodeSampleRates(formatId: UInt): List<Int> =
  memScoped {
    val specifier = alloc<UIntVar>().also { it.value = formatId }
    val size = alloc<UIntVar>()
    if (AudioFormatGetPropertyInfo(
        kAudioFormatProperty_AvailableEncodeSampleRates,
        UInt.SIZE_BYTES.toUInt(),
        specifier.ptr,
        size.ptr,
      ) != 0
    ) {
      return emptyList()
    }
    val count = size.value.toInt() / sizeOf<AudioValueRange>().toInt()
    val ranges = allocArray<AudioValueRange>(count)
    if (AudioFormatGetProperty(
        kAudioFormatProperty_AvailableEncodeSampleRates,
        UInt.SIZE_BYTES.toUInt(),
        specifier.ptr,
        size.ptr,
        ranges,
      ) != 0
    ) {
      return emptyList()
    }
    CANDIDATE_RATES.filter { rate ->
      (0 until count).any { index ->
        val range = ranges[index]
        (range.mMinimum == 0.0 && range.mMaximum == 0.0) || rate.toDouble() in range.mMinimum..range.mMaximum
      }
    }
  }

@OptIn(ExperimentalForeignApi::class)
private fun opensConverter(
  formatId: UInt,
  sampleRate: Int,
): Boolean =
  memScoped {
    val source = alloc<AudioStreamBasicDescription>()
    source.mSampleRate = sampleRate.toDouble()
    source.mFormatID = kAudioFormatLinearPCM
    source.mFormatFlags = kAudioFormatFlagIsSignedInteger or kAudioFormatFlagIsPacked
    source.mBytesPerPacket = PCM_FRAME_BYTES
    source.mFramesPerPacket = 1u
    source.mBytesPerFrame = PCM_FRAME_BYTES
    source.mChannelsPerFrame = 2u
    source.mBitsPerChannel = PCM_BITS
    val destination = alloc<AudioStreamBasicDescription>()
    destination.mSampleRate = sampleRate.toDouble()
    destination.mFormatID = formatId
    destination.mChannelsPerFrame = 2u
    val converter = alloc<AudioConverterRefVar>()
    val status = AudioConverterNew(source.ptr, destination.ptr, converter.ptr)
    converter.value?.let { AudioConverterDispose(it) }
    status == 0
  }

private val PROBED_ORDER = listOf(AudioCodec.Alac, AudioCodec.Opus, AudioCodec.Flac)

private val CANDIDATE_RATES =
  listOf(8_000, 11_025, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000, 88_200, 96_000)

private const val PCM_FRAME_BYTES = 4u
private const val PCM_BITS = 16u

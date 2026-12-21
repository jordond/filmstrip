package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.FilmstripError
import kotlinx.cinterop.BooleanVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFoundation.AVAssetReaderTrackOutput
import platform.AudioToolbox.ExtAudioFileCreateWithURL
import platform.AudioToolbox.ExtAudioFileDispose
import platform.AudioToolbox.ExtAudioFileRef
import platform.AudioToolbox.ExtAudioFileRefVar
import platform.AudioToolbox.ExtAudioFileSetProperty
import platform.AudioToolbox.ExtAudioFileWrite
import platform.AudioToolbox.kAudioFileCAFType
import platform.AudioToolbox.kAudioFileFlags_EraseFile
import platform.AudioToolbox.kExtAudioFileProperty_ClientDataFormat
import platform.CoreAudioTypes.AudioBufferList
import platform.CoreAudioTypes.AudioStreamBasicDescription
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.CoreAudioTypes.kLinearPCMFormatFlagIsFloat
import platform.CoreAudioTypes.kLinearPCMFormatFlagIsPacked
import platform.CoreAudioTypes.kLinearPCMFormatFlagIsSignedInteger
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFURLRef
import platform.CoreMedia.CMSampleBufferCopyPCMDataIntoAudioBufferList
import platform.CoreMedia.CMSampleBufferGetNumSamples
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSURL
import platform.darwin.OSStatus
import platform.posix.memcpy
import platform.posix.memset

@OptIn(ExperimentalForeignApi::class)
internal class DecodedFeed(
  private val decode: AVAssetReaderTrackOutput,
  private val format: AVAudioFormat,
) {
  private var decoded = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = RENDER_BLOCK_FRAMES)
  private var offset = 0
  private var ended = false

  var failedStatus: Int? = null
    private set

  fun fill(
    silence: CPointer<BooleanVar>?,
    frames: UInt,
    list: CPointer<AudioBufferList>?,
  ): OSStatus {
    val output = list?.pointed ?: return NO_ERROR
    val wanted = frames.toInt()
    var filled = 0
    while (filled < wanted) {
      if (offset >= decoded.frameLength.toInt() && !nextBuffer()) break
      val take = minOf(wanted - filled, decoded.frameLength.toInt() - offset)
      val channels = decoded.floatChannelData ?: break
      for (channel in 0 until output.mNumberBuffers.toInt()) {
        val into = output.mBuffers[channel].mData?.reinterpret<FloatVar>() ?: continue
        val from = channels[channel] ?: continue
        memcpy(into + filled, from + offset, (take * Float.SIZE_BYTES).convert())
      }
      offset += take
      filled += take
    }
    if (filled < wanted) {
      for (channel in 0 until output.mNumberBuffers.toInt()) {
        val into = output.mBuffers[channel].mData?.reinterpret<FloatVar>() ?: continue
        memset(into + filled, 0, ((wanted - filled) * Float.SIZE_BYTES).convert())
      }
      if (filled == 0) silence?.pointed?.value = true
    }
    return NO_ERROR
  }

  private fun nextBuffer(): Boolean {
    while (!ended) {
      val buffer = decode.copyNextSampleBuffer()
      if (buffer == null) {
        ended = true
        return false
      }
      try {
        val count = CMSampleBufferGetNumSamples(buffer).toInt()
        if (count == 0) continue
        if (count.toUInt() > decoded.frameCapacity) {
          decoded = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = count.toUInt())
        }
        decoded.frameLength = count.toUInt()
        val status = CMSampleBufferCopyPCMDataIntoAudioBufferList(buffer, 0, count, decoded.mutableAudioBufferList)
        if (status != NO_ERROR) {
          failedStatus = status
          ended = true
          decoded.frameLength = 0u
          return false
        }
        offset = 0
        return true
      } finally {
        CFRelease(buffer)
      }
    }
    return false
  }
}

@OptIn(ExperimentalForeignApi::class)
internal class StretchFile(
  path: String,
  client: AVAudioFormat,
  channels: Int,
  float: Boolean,
  private val source: String,
) {
  private val file: ExtAudioFileRef =
    memScoped {
      val bytes = if (float) FLOAT_BYTES_PER_SAMPLE else INT16_BYTES_PER_SAMPLE
      val fileFormat =
        alloc<AudioStreamBasicDescription> {
          mSampleRate = client.sampleRate
          mFormatID = kAudioFormatLinearPCM
          mFormatFlags =
            (if (float) kLinearPCMFormatFlagIsFloat else kLinearPCMFormatFlagIsSignedInteger) or
            kLinearPCMFormatFlagIsPacked
          mBytesPerPacket = (channels * bytes).convert()
          mFramesPerPacket = 1u
          mBytesPerFrame = (channels * bytes).convert()
          mChannelsPerFrame = channels.convert()
          mBitsPerChannel = (bytes * Byte.SIZE_BITS).convert()
        }
      val opened = alloc<ExtAudioFileRefVar>()
      val url: CFURLRef? = CFBridgingRetain(NSURL.fileURLWithPath(path))?.reinterpret()
      val created =
        ExtAudioFileCreateWithURL(
          url,
          kAudioFileCAFType,
          fileFormat.ptr,
          null,
          kAudioFileFlags_EraseFile,
          opened.ptr,
        )
      url?.let { CFRelease(it) }
      val file = opened.value
      if (created != NO_ERROR || file == null) throw AudioStretchFailure(unwritten(source, created))
      val described =
        ExtAudioFileSetProperty(
          file,
          kExtAudioFileProperty_ClientDataFormat,
          sizeOf<AudioStreamBasicDescription>().convert(),
          client.streamDescription,
        )
      if (described != NO_ERROR) {
        ExtAudioFileDispose(file)
        throw AudioStretchFailure(unwritten(source, described))
      }
      file
    }

  fun write(block: AVAudioPCMBuffer) {
    val status = ExtAudioFileWrite(file, block.frameLength, block.audioBufferList)
    if (status != NO_ERROR) throw AudioStretchFailure(unwritten(source, status))
  }

  private fun unwritten(
    source: String,
    code: Int,
  ): FilmstripError = FilmstripError.Underlying(code, "The rendered audio of $source could not be written to a file.")

  fun close() {
    ExtAudioFileDispose(file)
  }
}

internal const val RENDER_BLOCK_FRAMES: UInt = 4_096u

internal const val INT16_BYTES_PER_SAMPLE: Int = 2

internal const val FLOAT_BYTES_PER_SAMPLE: Int = 4

private const val NO_ERROR = 0

package dev.jordond.filmstrip.media3.internal.encoder

import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.transformer.Codec
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.transform.internal.encode.audioBlockFrames

internal class AacTailPad(
  private val delegate: Codec,
  val tailUnits: Long,
) : Codec by delegate {
  private val padBuffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)
  private var fedBytes = 0L
  private var tail: Tail? = null

  override fun maybeDequeueInputBuffer(inputBuffer: DecoderInputBuffer): Boolean {
    val tail = tail ?: return delegate.maybeDequeueInputBuffer(inputBuffer)
    while (!tail.ended && delegate.maybeDequeueInputBuffer(padBuffer)) {
      queue(tail)
    }
    return false
  }

  override fun queueInputBuffer(inputBuffer: DecoderInputBuffer) {
    if (!inputBuffer.isEndOfStream) {
      fedBytes += inputBuffer.data?.remaining() ?: 0
      delegate.queueInputBuffer(inputBuffer)
      return
    }
    check(inputBuffer.data?.hasRemaining() != true) { "media3's end of stream carried PCM, which the pad would drop" }
    val format = pcmFormatOf(delegate.configurationFormat)
    val fedFrames = fedBytes / format.bytesPerFrame
    val padFrames = aacTailPadFrames(fedFrames, format.sampleRate) - tailUnits * aacBlockFrames(format.sampleRate)
    val started = Tail(format, inputBuffer.timeUs, padFrames * format.bytesPerFrame)
    tail = started
    padBuffer.data = inputBuffer.data
    inputBuffer.data = null
    queue(started)
  }

  private fun queue(tail: Tail) {
    padBuffer.clear()
    val data = checkNotNull(padBuffer.data)
    val frameBytes = tail.format.bytesPerFrame
    val bytes = minOf(tail.remainingBytes, data.remaining().toLong() / frameBytes * frameBytes)
    repeat(bytes.toInt()) { data.put(0) }
    data.flip()
    padBuffer.timeUs = tail.timeUs()
    if (bytes == 0L) {
      padBuffer.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
      tail.ended = true
    }
    tail.remainingBytes -= bytes
    tail.queuedBytes += bytes
    delegate.queueInputBuffer(padBuffer)
  }

  private fun pcmFormatOf(configured: Format): AudioFormat {
    val encoding = configured.pcmEncoding.takeIf { it != Format.NO_VALUE } ?: C.ENCODING_PCM_16BIT
    return AudioFormat(configured.sampleRate, configured.channelCount, encoding)
  }

  private class Tail(
    val format: AudioFormat,
    val startUs: Long,
    var remainingBytes: Long,
  ) {
    var queuedBytes = 0L
    var ended = false

    fun timeUs(): Long = startUs + queuedBytes / format.bytesPerFrame * C.MICROS_PER_SECOND / format.sampleRate
  }
}

internal fun aacTailPadFrames(
  fedFrames: Long,
  sampleRate: Int,
): Long {
  val block = aacBlockFrames(sampleRate)
  val covered = fedFrames + AAC_PRIMING_FRAMES
  val units = (covered + block - 1) / block
  return units * block - fedFrames
}

internal fun aacTailPadded(
  created: Codec,
  sdkInt: Int,
): Codec = aacTailUnits(created.name, sdkInt)?.let { AacTailPad(created, it) } ?: created

internal fun aacTailUnits(
  encoder: String,
  sdkInt: Int,
): Long? =
  when {
    encoder == CODEC2_AAC_ENCODER && sdkInt <= Build.VERSION_CODES.VANILLA_ICE_CREAM -> 0
    encoder == OMX_AAC_ENCODER -> 1
    else -> null
  }

internal fun aacBlockFrames(sampleRate: Int): Long = checkNotNull(audioBlockFrames(AudioCodec.Aac, sampleRate))

internal const val AAC_PRIMING_FRAMES = 2_048L

internal const val CODEC2_AAC_ENCODER = "c2.android.aac.encoder"

internal const val OMX_AAC_ENCODER = "OMX.google.aac.encoder"

package dev.jordond.filmstrip.media3

import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.transformer.Codec
import dev.jordond.filmstrip.transform.internal.encode.OPUS_SAMPLE_RATE
import org.junit.AssumptionViolatedException
import java.nio.ByteOrder
import kotlin.test.fail

internal class EncodedOpus(
  val name: String,
  val packets: Int,
  val bytes: Long,
  val preSkip: Int,
  val encoderDelay: Int,
)

internal fun encodeOpus(
  frames: Int,
  factory: Codec.EncoderFactory,
  bitrate: Int = DEFAULT_BIT_RATE,
  sampleAt: (Int) -> Short,
): EncodedOpus {
  val format =
    Format
      .Builder()
      .setSampleMimeType(MimeTypes.AUDIO_OPUS)
      .setSampleRate(OPUS_SAMPLE_RATE)
      .setChannelCount(CHANNELS)
      .setPcmEncoding(C.ENCODING_PCM_16BIT)
      .setAverageBitrate(bitrate)
      .build()
  val codec =
    try {
      factory.createForAudioEncoding(format, null)
    } catch (thrown: Exception) {
      throw AssumptionViolatedException("no Opus encoder on API ${Build.VERSION.SDK_INT}: $thrown")
    }
  var packets = 0
  var bytes = 0L
  try {
    val input = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)
    var fed = 0
    val deadline = System.nanoTime() + CODEC_BUDGET_NANOS
    while (!codec.isEnded) {
      if (System.nanoTime() >= deadline) fail("the encoder never ended its stream on $frames frames")
      if (codec.maybeDequeueInputBuffer(input)) {
        val buffer = checkNotNull(input.data).order(ByteOrder.nativeOrder())
        val count = minOf(buffer.remaining() / (CHANNELS * SAMPLE_BYTES), frames - fed, CHUNK_FRAMES)
        repeat(count) { index ->
          val sample = sampleAt(fed + index)
          repeat(CHANNELS) { buffer.putShort(sample) }
        }
        buffer.flip()
        input.timeUs = fed * C.MICROS_PER_SECOND / OPUS_SAMPLE_RATE
        fed += count
        if (count == 0) input.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
        codec.queueInputBuffer(input)
      }
      val output = codec.outputBuffer ?: continue
      if (output.hasRemaining()) {
        packets++
        bytes += output.remaining()
      }
      codec.releaseOutputBuffer(false)
    }
    val written = checkNotNull(codec.outputFormat)
    return EncodedOpus(codec.name, packets, bytes, preSkipOf(written), written.encoderDelay)
  } finally {
    codec.release()
  }
}

private fun preSkipOf(written: Format): Int {
  val head = written.initializationData.first()
  return (head[PRE_SKIP_AT].toInt() and BYTE_MASK) or ((head[PRE_SKIP_AT + 1].toInt() and BYTE_MASK) shl BYTE_BITS)
}

private const val DEFAULT_BIT_RATE = 96_000
private const val CHANNELS = 2
private const val SAMPLE_BYTES = 2
private const val CHUNK_FRAMES = 960
private const val CODEC_BUDGET_NANOS = 30_000_000_000L
private const val PRE_SKIP_AT = 10
private const val BYTE_MASK = 0xFF
private const val BYTE_BITS = 8

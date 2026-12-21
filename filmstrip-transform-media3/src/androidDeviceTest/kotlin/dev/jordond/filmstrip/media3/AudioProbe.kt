package dev.jordond.filmstrip.media3

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.inspector.MediaExtractorCompat
import dev.jordond.filmstrip.test.ToneAnalysis
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal class DecodedAudio(
  val samples: FloatArray,
  val sampleRate: Int,
) {
  val duration: Duration get() = samplesToDuration(samples.size, sampleRate)

  fun amplitudeOver(
    from: Duration,
    length: Duration,
    frequencyHz: Int,
  ): Float =
    ToneAnalysis.amplitudeOver(
      samples = samples,
      from = durationToSamples(from, sampleRate),
      length = durationToSamples(length, sampleRate),
      frequencyHz = frequencyHz,
      sampleRate = sampleRate,
    )
}

internal fun decodeAudio(file: File): DecodedAudio {
  val extractor = MediaExtractorCompat()
  try {
    extractor.setDataSource(Uri.fromFile(file), 0L)
    val track =
      (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).isAudio }
        ?: throw AssertionError("${file.name} carries no audio track to decode")
    extractor.selectTrack(track)

    val format = extractor.getTrackFormat(track)
    val delay =
      if (format.containsKey(MediaFormat.KEY_ENCODER_DELAY)) format.getInteger(MediaFormat.KEY_ENCODER_DELAY) else 0
    format.setInteger(MediaFormat.KEY_ENCODER_DELAY, 0)
    val mimeType = format.getString(MediaFormat.KEY_MIME) ?: throw AssertionError("the audio track names no MIME type")
    val codec = MediaCodec.createDecoderByType(mimeType)
    return try {
      codec.configure(format, null, null, 0)
      codec.start()
      codec.drain(extractor).withoutLeading(delay)
    } finally {
      runCatching { codec.stop() }
      codec.release()
    }
  } finally {
    extractor.release()
  }
}

private fun DecodedAudio.withoutLeading(frames: Int): DecodedAudio =
  DecodedAudio(samples.copyOfRange(frames.coerceIn(0, samples.size), samples.size), sampleRate)

private fun MediaCodec.drain(extractor: MediaExtractorCompat): DecodedAudio {
  val pcm = ByteArrayOutputStream()
  val info = MediaCodec.BufferInfo()
  var format = outputFormat
  var fed = false
  var drained = false
  val deadline = System.nanoTime() + DECODE_BUDGET.inWholeNanoseconds

  while (!drained) {
    if (System.nanoTime() > deadline) throw AssertionError("the audio decoder stalled after $DECODE_BUDGET")

    if (!fed) {
      val input = dequeueInputBuffer(WAIT_MICROS)
      if (input >= 0) {
        val buffer = requireNotNull(getInputBuffer(input)) { "the codec handed back no input buffer" }
        val read = extractor.readSampleData(buffer, 0)
        if (read < 0) {
          queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
          fed = true
        } else {
          queueInputBuffer(input, 0, read, extractor.sampleTime, 0)
          extractor.advance()
        }
      }
    }

    val output = dequeueOutputBuffer(info, WAIT_MICROS)
    if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = outputFormat
    if (output < 0) continue

    if (info.size > 0) {
      val buffer = requireNotNull(getOutputBuffer(output)) { "the codec handed back no output buffer" }
      val chunk = ByteArray(info.size)
      buffer.position(info.offset)
      buffer.get(chunk)
      pcm.write(chunk)
    }
    releaseOutputBuffer(output, false)
    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) drained = true
  }

  val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
  return DecodedAudio(
    samples = ToneAnalysis.toMono(pcm.toByteArray().toSamples(format.pcmEncoding), channels),
    sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
  )
}

private fun ByteArray.toSamples(encoding: Int): FloatArray {
  val buffer = ByteBuffer.wrap(this).order(ByteOrder.nativeOrder())
  return when (encoding) {
    AudioFormat.ENCODING_PCM_FLOAT -> FloatArray(size / Float.SIZE_BYTES) { buffer.getFloat() }
    AudioFormat.ENCODING_PCM_16BIT -> FloatArray(size / Short.SIZE_BYTES) { buffer.getShort() / SHORT_FULL_SCALE }
    else -> throw AssertionError("the decoder produced PCM encoding $encoding, which nothing here reads")
  }
}

private val MediaFormat.isAudio: Boolean
  get() = getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true

private val MediaFormat.pcmEncoding: Int
  get() =
    if (containsKey(MediaFormat.KEY_PCM_ENCODING)) {
      getInteger(MediaFormat.KEY_PCM_ENCODING)
    } else {
      AudioFormat.ENCODING_PCM_16BIT
    }

private fun durationToSamples(
  time: Duration,
  sampleRate: Int,
): Int = (time.inWholeMicroseconds * sampleRate / MICROS_PER_SECOND).toInt()

private fun samplesToDuration(
  samples: Int,
  sampleRate: Int,
): Duration = (samples.toDouble() / sampleRate).seconds

private val DECODE_BUDGET = 60.seconds

private const val WAIT_MICROS = 10_000L
private const val MICROS_PER_SECOND = 1_000_000L
private const val SHORT_FULL_SCALE = 32_768f

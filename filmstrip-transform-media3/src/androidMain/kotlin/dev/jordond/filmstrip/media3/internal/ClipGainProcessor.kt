package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.Util
import androidx.media3.transformer.Composition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import java.nio.ByteBuffer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

internal class ClipGainProcessor(
  gain: ResolvedGain,
) : BaseAudioProcessor() {
  @Volatile
  var gain: ResolvedGain = gain
    private set

  private var position = 0L

  fun swap(gain: ResolvedGain) {
    this.gain = gain
  }

  override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
    when (inputAudioFormat.encoding) {
      C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT -> inputAudioFormat
      else -> throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
    }

  override fun queueInput(inputBuffer: ByteBuffer) {
    if (!inputBuffer.hasRemaining()) return
    val format = inputAudioFormat
    val frames = inputBuffer.remaining() / format.bytesPerFrame
    val output = replaceOutputBuffer(frames * format.bytesPerFrame)
    val curve = gain
    val held = curve.constant
    if (held == UNITY) {
      val whole = inputBuffer.limit()
      inputBuffer.limit(inputBuffer.position() + frames * format.bytesPerFrame)
      output.put(inputBuffer)
      inputBuffer.limit(whole)
    } else {
      val float = format.encoding == C.ENCODING_PCM_FLOAT
      for (frame in 0 until frames) {
        val factor = held ?: curve.gainAt(clipTimeOf(position + frame, format.sampleRate))
        repeat(format.channelCount) {
          if (float) {
            output.putFloat((inputBuffer.getFloat() * factor).coerceIn(-FLOAT_FULL_SCALE, FLOAT_FULL_SCALE))
          } else {
            val scaled = (inputBuffer.getShort() * factor).toInt()
            output.putShort(scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
          }
        }
      }
    }
    position += frames
    output.flip()
  }

  override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
    val format = inputAudioFormat
    if (format == AudioProcessor.AudioFormat.NOT_SET) return
    position = Util.durationUsToSampleCount(streamMetadata.positionOffsetUs, format.sampleRate)
  }

  override fun onReset() {
    position = 0L
  }

  private companion object {
    const val UNITY = 1f
    const val FLOAT_FULL_SCALE = 1f
  }
}

internal fun Composition.liveGainProcessors(): Map<KernelStream, ClipGainProcessor> =
  buildMap {
    sequences.forEachIndexed { sequence, items ->
      items.editedMediaItems.forEachIndexed { item, edited ->
        edited.effects.audioProcessors
          .firstNotNullOfOrNull { it as? ClipGainProcessor }
          ?.let { put(KernelStream(sequence, item), it) }
      }
    }
  }

internal fun clipTimeOf(
  frames: Long,
  sampleRate: Int,
): Duration = (frames / sampleRate).seconds + ((frames % sampleRate) * NANOS_PER_SECOND / sampleRate).nanoseconds

private const val NANOS_PER_SECOND = 1_000_000_000L

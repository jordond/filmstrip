package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.EMPTY_BUFFER
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.audio.SpeedProvider
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.min

internal class StepStretch(
  private val pace: SpeedProvider,
) : AudioProcessor {
  private var pendingFormat = AudioFormat.NOT_SET
  private var format = AudioFormat.NOT_SET
  private val stretches = ArrayDeque<Stretch>()
  private var framesRead = 0L
  private var inputEnded = false

  override fun configure(inputAudioFormat: AudioFormat): AudioFormat {
    if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
      throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
    }
    pendingFormat = inputAudioFormat
    return inputAudioFormat
  }

  override fun isActive(): Boolean = pendingFormat != AudioFormat.NOT_SET

  override fun queueInput(inputBuffer: ByteBuffer) {
    if (!inputBuffer.hasRemaining() || stretches.size > 1) return
    val limit = inputBuffer.limit()
    val next = pace.getNextSpeedChangeTimeUs(timeUsOf(framesRead))
    val boundary = if (next == C.TIME_UNSET) null else framesAt(next)
    if (boundary != null) {
      val bytesLeft = (boundary - framesRead) * format.bytesPerFrame
      inputBuffer.limit(min(limit.toLong(), inputBuffer.position() + bytesLeft).toInt())
    }
    val from = inputBuffer.position()
    stretches.last().queueInput(inputBuffer)
    framesRead += (inputBuffer.position() - from) / format.bytesPerFrame
    inputBuffer.limit(limit)
    if (boundary != null && framesRead >= boundary) {
      stretches.last().queueEndOfStream()
      stretches.addLast(stretchAt(framesRead))
    }
  }

  override fun queueEndOfStream() {
    inputEnded = true
    stretches.last().queueEndOfStream()
  }

  override fun getOutput(): ByteBuffer {
    while (true) {
      val head = stretches.first()
      val output = head.output
      if (stretches.size == 1 || !head.isEnded) return output
      stretches.removeFirst()
      if (output.hasRemaining()) return output
    }
  }

  override fun isEnded(): Boolean = inputEnded && stretches.size == 1 && stretches.first().isEnded

  override fun flush(streamMetadata: StreamMetadata) {
    format = pendingFormat
    framesRead = streamMetadata.positionOffsetUs * format.sampleRate / C.MICROS_PER_SECOND
    inputEnded = false
    stretches.clear()
    stretches.addLast(stretchAt(framesRead))
  }

  override fun reset() {
    stretches.clear()
    pendingFormat = AudioFormat.NOT_SET
    format = AudioFormat.NOT_SET
    framesRead = 0
    inputEnded = false
  }

  private fun stretchAt(frames: Long): Stretch {
    val sonic =
      SonicAudioProcessor().apply {
        setSpeed(pace.getSpeed(timeUsOf(frames)))
        configure(format)
      }
    return if (sonic.isActive) SonicStretch(sonic) else Passthrough()
  }

  private fun timeUsOf(frames: Long): Long = frames * C.MICROS_PER_SECOND / format.sampleRate

  private fun framesAt(timeUs: Long): Long = ceil(timeUs.toDouble() * format.sampleRate / C.MICROS_PER_SECOND).toLong()
}

private sealed interface Stretch {
  val output: ByteBuffer
  val isEnded: Boolean

  fun queueInput(input: ByteBuffer)

  fun queueEndOfStream()
}

private class SonicStretch(
  private val sonic: SonicAudioProcessor,
) : Stretch {
  init {
    sonic.flush(StreamMetadata.DEFAULT)
  }

  override val output: ByteBuffer get() = sonic.output

  override val isEnded: Boolean get() = sonic.isEnded

  override fun queueInput(input: ByteBuffer) = sonic.queueInput(input)

  override fun queueEndOfStream() = sonic.queueEndOfStream()
}

private class Passthrough : Stretch {
  private var pending: ByteBuffer = EMPTY_BUFFER
  private var store: ByteBuffer = EMPTY_BUFFER
  private var ended = false

  override val output: ByteBuffer
    get() = pending.also { pending = EMPTY_BUFFER }

  override val isEnded: Boolean get() = ended && !pending.hasRemaining()

  override fun queueInput(input: ByteBuffer) {
    if (pending.hasRemaining()) return
    if (store.capacity() < input.remaining()) {
      store = ByteBuffer.allocateDirect(input.remaining()).order(ByteOrder.nativeOrder())
    }
    store.clear()
    store.put(input)
    store.flip()
    pending = store
  }

  override fun queueEndOfStream() {
    ended = true
  }
}

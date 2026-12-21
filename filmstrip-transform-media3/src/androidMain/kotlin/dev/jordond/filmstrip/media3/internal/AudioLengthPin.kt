package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import dev.jordond.filmstrip.edit.audioFramesOf
import java.nio.ByteBuffer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal class AudioLengthPin(
  private val length: Duration,
  private val reportsLength: Boolean,
  val pads: Boolean,
) : BaseAudioProcessor() {
  private var bytesLeft = 0L
  private var started = false
  private var ended = false

  override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
    if (inputAudioFormat.encoding == C.ENCODING_INVALID) {
      throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
    } else {
      inputAudioFormat
    }

  override fun queueInput(inputBuffer: ByteBuffer) {
    val available = inputBuffer.remaining()
    if (available == 0) return
    started = true
    val taken = minOf(available.toLong(), bytesLeft).toInt()
    val output = replaceOutputBuffer(taken)
    val limit = inputBuffer.limit()
    inputBuffer.limit(inputBuffer.position() + taken)
    output.put(inputBuffer)
    inputBuffer.limit(limit)
    inputBuffer.position(limit)
    output.flip()
    bytesLeft -= taken
  }

  override fun getOutput(): ByteBuffer {
    if (owesSilence() && ended && !hasPendingOutput()) {
      val frameBytes = inputAudioFormat.bytesPerFrame
      val size = minOf(bytesLeft, PADDING_BLOCK_BYTES - PADDING_BLOCK_BYTES % frameBytes).toInt()
      val output = replaceOutputBuffer(size)
      repeat(size) { output.put(0) }
      output.flip()
      bytesLeft -= size
    }
    return super.getOutput()
  }

  override fun getDurationAfterProcessorApplied(durationUs: Long): Long =
    if (reportsLength && durationUs != 0L) length.inWholeMicroseconds else durationUs

  override fun isEnded(): Boolean = super.isEnded() && !owesSilence()

  private fun owesSilence(): Boolean = pads && started && bytesLeft > 0

  override fun onQueueEndOfStream() {
    ended = true
  }

  override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
    ended = false
    started = false
    val format = inputAudioFormat
    val opens = audioFramesOf(streamMetadata.positionOffsetUs.microseconds, format.sampleRate)
    val frames = (audioFramesOf(length, format.sampleRate) - opens).coerceAtLeast(0L)
    bytesLeft = frames * format.bytesPerFrame
  }

  override fun onReset() {
    bytesLeft = 0L
    started = false
    ended = false
  }

  private companion object {
    const val PADDING_BLOCK_BYTES = 16_384L
  }
}

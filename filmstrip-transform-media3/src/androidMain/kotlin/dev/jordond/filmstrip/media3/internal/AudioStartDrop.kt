package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import dev.jordond.filmstrip.edit.audioFramesOf
import java.nio.ByteBuffer
import kotlin.time.Duration

internal class AudioStartDrop(
  private val lead: Duration,
) : BaseAudioProcessor() {
  private var bytesLeft = 0L
  private var started = false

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
    val dropped = minOf(available.toLong(), bytesLeft).toInt()
    bytesLeft -= dropped
    inputBuffer.position(inputBuffer.position() + dropped)
    val output = replaceOutputBuffer(inputBuffer.remaining())
    output.put(inputBuffer)
    output.flip()
  }

  override fun getDurationAfterProcessorApplied(durationUs: Long): Long =
    if (durationUs == C.TIME_UNSET) durationUs else (durationUs - lead.inWholeMicroseconds).coerceAtLeast(0)

  override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
    bytesLeft = if (started) 0L else audioFramesOf(lead, inputAudioFormat.sampleRate) * inputAudioFormat.bytesPerFrame
  }

  override fun onReset() {
    bytesLeft = 0L
    started = false
  }
}

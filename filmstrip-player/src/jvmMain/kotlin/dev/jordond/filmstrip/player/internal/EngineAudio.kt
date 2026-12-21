package dev.jordond.filmstrip.player.internal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal class AudioOutput(
  val opens: () -> Boolean,
  val open: () -> PreviewAudioSink?,
)

internal class EngineAudio(
  private val output: AudioOutput,
  private val refused: (String) -> Unit,
) {
  private val lock = Any()
  private var sink: PreviewAudioSink? = null
  private var tried = false

  @Volatile
  var volume: Float = 1f

  suspend fun sink(): PreviewAudioSink? =
    withContext(Dispatchers.IO + NonCancellable) {
      synchronized(lock) {
        if (!tried) {
          tried = true
          sink = output.open()
          if (sink == null) refused(NO_LINE_MESSAGE)
        }
        sink
      }
    }

  fun stalled() {
    refused(STALL_MESSAGE)
  }

  fun flush(token: Int) {
    synchronized(lock) { sink }?.flush(token)
  }

  fun close() {
    synchronized(lock) {
      sink?.close()
      sink = null
      tried = false
    }
  }

  fun scale(
    block: ByteArray,
    length: Int,
  ) {
    val gain = volume
    if (gain >= 1f) return
    var at = 0
    while (at + 1 < length) {
      val sample = (block[at].toInt() and BYTE_MASK) or (block[at + 1].toInt() shl BYTE_BITS)
      val scaled = (sample * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
      block[at] = scaled.toByte()
      block[at + 1] = (scaled shr BYTE_BITS).toByte()
      at += 2
    }
  }

  private companion object {
    const val BYTE_MASK = 0xFF

    const val BYTE_BITS = 8

    const val STALL_MESSAGE = "The Java Sound line stopped moving, so the preview carries on without sound."

    const val NO_LINE_MESSAGE = "The machine refused a Java Sound line, so the preview plays without sound."
  }
}

internal const val JAVA_SOUND_NO_LINE: String = "javasound.noLine"

package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.ffmpeg.internal.preview.JAVA_SOUND_LINE_RATE
import dev.jordond.filmstrip.ffmpeg.internal.preview.PREVIEW_AUDIO_CHANNELS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import kotlin.concurrent.withLock
import kotlin.coroutines.coroutineContext
import kotlin.math.min

internal interface PreviewAudioSink {
  val playedFrames: Long

  suspend fun write(
    token: Int,
    block: ByteArray,
    length: Int,
  )

  fun start()

  fun stop()

  fun flush(token: Int)

  fun close()
}

internal val SINK_RATE: Int = JAVA_SOUND_LINE_RATE

private const val SAMPLE_BITS = 16

internal val SINK_FRAME_BYTES: Int = PREVIEW_AUDIO_CHANNELS * SAMPLE_BITS / Byte.SIZE_BITS

private const val BUFFER_MILLIS = 100

private const val POLL_MILLIS = 10L

internal val SINK_FORMAT: AudioFormat =
  AudioFormat(SINK_RATE.toFloat(), SAMPLE_BITS, PREVIEW_AUDIO_CHANNELS, true, false)

internal class LineProbe(
  private val open: () -> SourceDataLine,
) {
  @Volatile
  private var found = false

  fun opens(): Boolean {
    if (found) return true
    return try {
      open().close()
      found = true
      true
    } catch (_: Exception) {
      false
    }
  }
}

internal val javaSoundProbe = LineProbe(::openLine)

internal fun openLine(): SourceDataLine {
  val line = AudioSystem.getSourceDataLine(SINK_FORMAT)
  line.open(SINK_FORMAT, SINK_RATE * BUFFER_MILLIS / MILLIS_PER_SECOND * SINK_FRAME_BYTES)
  return line
}

private const val MILLIS_PER_SECOND = 1000

internal fun openJavaSoundSink(): PreviewAudioSink? =
  try {
    JavaSoundSink(openLine())
  } catch (_: Exception) {
    null
  }

internal class JavaSoundSink(
  private val line: SourceDataLine,
) : PreviewAudioSink {
  private val lock = ReentrantLock()
  private val changed = lock.newCondition()
  private var current = 0
  private var closed = false

  @Volatile
  private var base = 0L

  override val playedFrames: Long get() = (line.longFramePosition - base).coerceAtLeast(0)

  override suspend fun write(
    token: Int,
    block: ByteArray,
    length: Int,
  ) {
    withContext(Dispatchers.IO) {
      var offset = 0
      lock.withLock {
        while (offset < length) {
          coroutineContext.ensureActive()
          if (closed || token != current) return@withContext
          val room = line.available() - line.available() % SINK_FRAME_BYTES
          val count = min(room, length - offset)
          if (count > 0) {
            offset += line.write(block, offset, count)
          } else {
            changed.await(POLL_MILLIS, TimeUnit.MILLISECONDS)
          }
        }
      }
    }
  }

  override fun start() {
    lock.withLock { if (!closed) line.start() }
  }

  override fun stop() {
    lock.withLock { if (!closed) line.stop() }
  }

  override fun flush(token: Int) {
    lock.withLock {
      current = token
      if (!closed) {
        line.stop()
        line.flush()
        base = line.longFramePosition
      }
      changed.signalAll()
    }
  }

  override fun close() {
    lock.withLock {
      if (closed) return
      closed = true
      line.stop()
      line.close()
      changed.signalAll()
    }
  }
}

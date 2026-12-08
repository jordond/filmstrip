package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewAudioStream
import dev.jordond.filmstrip.player.internal.PreviewAudioSink
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.CopyOnWriteArrayList

internal class FakeSink : PreviewAudioSink {
  private val written = CopyOnWriteArrayList<ByteArray>()
  val flushes = CopyOnWriteArrayList<Int>()

  @Volatile
  private var current = 0

  @Volatile
  var running: Boolean = false
    private set

  @Volatile
  var starts: Int = 0
    private set

  @Volatile
  var closed: Boolean = false
    private set

  @Volatile
  override var playedFrames: Long = 0

  val bytes: ByteArray get() = written.fold(ByteArray(0)) { all, block -> all + block }

  override suspend fun write(
    token: Int,
    block: ByteArray,
    length: Int,
  ) {
    if (token == current) written += block.copyOf(length)
  }

  override fun start() {
    running = true
    starts++
  }

  override fun stop() {
    running = false
  }

  override fun flush(token: Int) {
    current = token
    flushes += token
    written.clear()
    running = false
    playedFrames = 0
  }

  override fun close() {
    closed = true
  }
}

internal class QueuedAudio(
  private val blocks: List<ByteArray>,
  private val end: CompletableDeferred<Unit>? = null,
) : PreviewAudioStream {
  private var next = 0

  @Volatile
  var closed: Boolean = false
    private set

  override suspend fun read(buffer: ByteArray): Int {
    if (closed) return -1
    if (next == blocks.size) {
      end?.await()
      return -1
    }
    val block = blocks[next++]
    block.copyInto(buffer)
    return block.size
  }

  override fun close() {
    closed = true
  }
}

internal fun samples(vararg values: Int): ByteArray {
  val out = ByteArray(values.size * 2)
  values.forEachIndexed { at, value ->
    out[at * 2] = value.toByte()
    out[at * 2 + 1] = (value shr 8).toByte()
  }
  return out
}

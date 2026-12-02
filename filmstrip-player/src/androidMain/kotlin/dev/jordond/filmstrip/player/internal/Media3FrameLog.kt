package dev.jordond.filmstrip.player.internal

import kotlin.concurrent.Volatile

internal class HandedFrame(
  val presentationTimeUs: Long,
  val handedNanos: Long,
)

internal class HandedFrames(
  val frames: List<HandedFrame>,
  val dropped: Int,
)

internal class Media3FrameLog(
  private val now: () -> Long,
) {
  @Volatile
  private var record: Record? = null

  fun start() {
    record = Record()
  }

  fun stop(): HandedFrames {
    val ended = record ?: return HandedFrames(emptyList(), 0)
    record = null
    return synchronized(ended) { HandedFrames(ended.frames.toList(), ended.dropped) }
  }

  fun handed(presentationTimeUs: Long) {
    val running = record ?: return
    val frame = HandedFrame(presentationTimeUs, now())
    synchronized(running) { running.frames += frame }
  }

  fun dropped(count: Int) {
    val running = record ?: return
    synchronized(running) { running.dropped += count }
  }

  private class Record {
    val frames = mutableListOf<HandedFrame>()
    var dropped = 0
  }
}

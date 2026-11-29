package dev.jordond.filmstrip.player.internal

import kotlin.concurrent.Volatile

/**
 * A frame the video graph handed the surface.
 *
 * @property presentationTimeUs The frame's stamp, in microseconds on the composition's timeline.
 * @property handedNanos When it was handed over, in nanoseconds on the log's clock.
 */
internal class HandedFrame(
  val presentationTimeUs: Long,
  val handedNanos: Long,
)

/**
 * What a [Media3FrameLog] recorded between its start and its stop.
 *
 * @property frames Each frame handed to the surface, in the order media3 handed them.
 * @property dropped How many video frames media3 reported dropping.
 */
internal class HandedFrames(
  val frames: List<HandedFrame>,
  val dropped: Int,
)

/**
 * Records the frames media3 hands the surface and the frames it reports dropping, for a test to read.
 *
 * Nothing is kept until [start], and what is reported before it or after [stop] is ignored. Frames are reported on
 * media3's playback thread and read from another.
 *
 * @param now The clock each frame is stamped with, in nanoseconds.
 */
internal class Media3FrameLog(
  private val now: () -> Long,
) {
  @Volatile
  private var record: Record? = null

  /**
   * Starts a fresh record, dropping one already running.
   */
  fun start() {
    record = Record()
  }

  /**
   * Ends the record and returns what it holds, which is nothing when none was running.
   */
  fun stop(): HandedFrames {
    val ended = record ?: return HandedFrames(emptyList(), 0)
    record = null
    return synchronized(ended) { HandedFrames(ended.frames.toList(), ended.dropped) }
  }

  /**
   * Notes a frame handed to the surface with the stamp [presentationTimeUs].
   */
  fun handed(presentationTimeUs: Long) {
    val running = record ?: return
    val frame = HandedFrame(presentationTimeUs, now())
    synchronized(running) { running.frames += frame }
  }

  /**
   * Notes [count] more video frames dropped.
   */
  fun dropped(count: Int) {
    val running = record ?: return
    synchronized(running) { running.dropped += count }
  }

  private class Record {
    val frames = mutableListOf<HandedFrame>()
    var dropped = 0
  }
}

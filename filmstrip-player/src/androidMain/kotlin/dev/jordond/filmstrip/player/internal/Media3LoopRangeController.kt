package dev.jordond.filmstrip.player.internal

import android.os.Handler
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@ExperimentalApi
internal class Media3LoopRangeController(
  private val loads: Media3GraphLoads,
  private val handler: Handler,
  private val player: () -> Player?,
  private val resolved: () -> ResolvedComposition?,
  private val guard: WrapGuard,
  private val playhead: () -> Duration,
  private val recordPosition: (Long) -> Unit,
  private val seekTo: (Duration) -> Unit,
  private val seekToWrap: (Duration) -> Unit,
  private val pause: () -> Unit,
  private val onLooped: (range: TimeRange) -> Unit,
  private val onRead: () -> Unit = {},
) {
  /**
   * The range playback loops over, or null when it does not loop.
   */
  var loopRange: TimeRange? = null
    private set

  var playbackRange: TimeRange? = null
    private set

  private var mirroring = false
  private val mirrorTick = Runnable { mirrorPlayhead() }

  fun setLoopRange(range: TimeRange?) {
    if (range != loopRange) {
      loopRange = range
      guard.rangeChanged()
    }
    range?.start?.takeIf { playhead() < it }?.let(seekTo)
  }

  fun setPlaybackRange(range: TimeRange?) {
    playbackRange = range
    range?.start?.takeIf { playhead() < it }?.let(seekTo)
  }

  /**
   * Starts reading the playhead on the player's thread, unless it already is.
   */
  fun startMirror() {
    if (!mirroring) {
      mirroring = true
      handler.post(mirrorTick)
    }
  }

  /**
   * Stops reading the playhead after the reading already queued.
   */
  fun stopMirror() {
    mirroring = false
  }

  /**
   * Where the loop range standing now wraps, or null when there is no range or nothing loaded.
   */
  fun wrap(): LoopWrap? = loopRange?.let(::loopWrapIn)

  private fun mirrorPlayhead() {
    val standing = player() ?: return
    val reading = standing.currentPosition
    val running = standing.playWhenReady
    loads.report {
      read(reading, running)
      onRead()
    }
    if (mirroring) handler.postDelayed(mirrorTick, MIRROR_INTERVAL_MS)
  }

  /**
   * Records a position media3 reported and keeps the loop and playback ranges honest against it.
   *
   * Every position media3 reports comes through here, so the playhead never reads one past the wrap before the wrap
   * has been issued.
   *
   * @param positionMs The position media3 reported, in its own milliseconds.
   * @param running Whether media3 was asked to play when it reported the position.
   */
  fun read(
    positionMs: Long,
    running: Boolean,
  ) {
    recordPosition(positionMs)
    onPlayhead(positionMs.milliseconds, running)
  }

  private fun onPlayhead(
    position: Duration,
    running: Boolean,
  ) {
    val loop = loopRange
    val wrap = loop?.let(::loopWrapIn)
    if (loop != null && wrap != null && position >= wrap.at && guard.mayWrap(running)) {
      wrapLoop(loop, wrap)
      return
    }

    val stopAt = playbackRange?.endExclusive ?: return
    if (position >= stopAt) {
      recordPosition(stopAt.inWholeMilliseconds)
      pause()
      seekTo(stopAt)
    }
  }

  /**
   * Answers media3 reaching the end of the composition inside the loop range, which is a wrap rather than an ending.
   *
   * The end is the only signal that always arrives, since the mirror stops reading once playback stops and may never
   * read a position at or past where the range stops. It wraps whenever [running] says the transport runs, whoever
   * started it. An end reported while a seek is on its way is from before that seek reached the player, and an end
   * with the transport stopped is a paused playhead at the end. Neither wraps, and neither is reported as an ending.
   *
   * @param running Whether media3 was asked to play when it reported the end.
   * @return whether the end fell inside the loop range, and so is not reported as an ending.
   */
  fun wrapsAtEnd(running: Boolean): Boolean {
    val loop = loopRange ?: return false
    val wrap = loopWrapIn(loop) ?: return false
    if (guard.mayWrap(running)) wrapLoop(loop, wrap)
    return true
  }

  private fun loopWrapIn(range: TimeRange): LoopWrap? {
    val loaded = resolved() ?: return null
    return loopWrapOf(range, loaded.duration, loaded.frameRate)
  }

  private fun wrapLoop(
    range: TimeRange,
    wrap: LoopWrap,
  ) {
    val rate = resolved()?.frameRate ?: return
    val landing = outputSlotTime(wrap.firstSlot, rate)
    seekToWrap(landing)
    onLooped(range)
  }

  companion object {
    /**
     * How long after one playhead reading the next is posted, roughly display rate, which is the ceiling.
     *
     * `positionFlow(tick)` snaps it down to whatever a collector asked for.
     */
    const val MIRROR_INTERVAL_MS = 16L
  }
}

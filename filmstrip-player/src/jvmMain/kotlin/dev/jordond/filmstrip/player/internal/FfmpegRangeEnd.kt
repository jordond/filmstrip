package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.media.FrameRate
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration

internal class FfmpegRangeEnd(
  private val presented: () -> PreviewFrame?,
  private val position: () -> Duration,
  private val moveTo: (Duration) -> Unit,
  private val redirected: (Duration) -> Unit,
  private val wanted: StateFlow<Boolean>,
  private val startPump: (from: Duration, onLanded: ((Duration) -> Unit)?) -> Unit,
  private val seekToWrap: (Duration) -> Unit,
  private val looped: (TimeRange) -> Unit,
  private val finish: (landed: Boolean) -> Unit,
) {
  private val guard = WrapGuard()

  var loopRange: TimeRange? = null
    private set

  private var landing: ((Duration) -> Unit)? = null

  private var latestSeek: ((Duration) -> Unit)? = null

  var playbackRange: TimeRange? = null

  fun setLoopRange(range: TimeRange?) {
    if (range == loopRange) return
    loopRange = range
    guard.rangeChanged()
  }

  fun reset() {
    guard.reset()
  }

  fun seekIssued(
    wrap: Boolean,
    onComplete: (Duration) -> Unit,
  ) {
    guard.seekIssued(wrap = wrap)
    latestSeek = onComplete
  }

  fun hold(onLanded: ((Duration) -> Unit)?) {
    settleLanding()
    landing = onLanded
  }

  fun dropLanding() {
    landing = null
  }

  fun settleLanding() {
    val callback = landing ?: return
    landing = null
    if (callback === latestSeek) {
      latestSeek = null
      guard.seekLanded(null)
    }
    callback(position())
  }

  fun reachedEnd(
    at: Duration,
    current: PreviewPlan,
  ): Boolean {
    val rate = current.frameRate
    val slot = outputSlotOf(at, rate)
    loopRange?.let { range ->
      loopWrapIn(range, current)?.takeIf { slot > it.lastSlot }?.let {
        wrapLoop(range, it, current)
        return true
      }
    }
    playbackRange?.takeIf { it.endsBefore(slot, rate) }?.let {
      finish(true)
      return true
    }
    return false
  }

  fun ranOut(
    landed: Boolean,
    current: PreviewPlan,
  ) {
    val shown = presented()?.takeIf { landed }?.let { outputSlotOf(it.position, current.frameRate) }
    val range = loopRange
    val wrap = range?.let { loopWrapIn(it, current) }?.takeIf { it.reachesEnd && it.lastSlot == shown }
    if (range != null && wrap != null && (wrapLoop(range, wrap, current) || wanted.value)) return
    finish(landed)
  }

  fun redirectOf(current: PreviewPlan): Long? {
    val callback = landing ?: return null
    if (callback !== latestSeek) return null
    val redirect = guard.seekLanded(loopRange?.let { loopWrapIn(it, current) })
    if (redirect == null) latestSeek = null
    return redirect
  }

  fun redirect(
    slot: Long,
    current: PreviewPlan,
  ) {
    val callback = landing
    landing = null
    val at = outputSlotTime(slot, current.frameRate)
    moveTo(at)
    redirected(at)
    startPump(position(), callback)
  }

  private fun loopWrapIn(
    range: TimeRange,
    current: PreviewPlan,
  ): LoopWrap? = loopWrapOf(range, current.resolved.duration, current.frameRate)

  private fun wrapLoop(
    range: TimeRange,
    wrap: LoopWrap,
    current: PreviewPlan,
  ): Boolean {
    if (!guard.mayWrap(running = wanted.value)) return false
    seekToWrap(outputSlotTime(wrap.firstSlot, current.frameRate))
    looped(range)
    return true
  }

  private fun TimeRange.endsBefore(
    slot: Long,
    rate: FrameRate,
  ): Boolean = lastSlotOf(this, rate)?.let { slot > it } ?: false
}

internal fun lastSlotOf(
  range: TimeRange,
  rate: FrameRate,
): Long? {
  if (range.endExclusive == null) return null
  val slots = outputSlotsOf(range, rate)
  return if (slots.isEmpty()) outputSlotOf(range.start, rate) else slots.last
}

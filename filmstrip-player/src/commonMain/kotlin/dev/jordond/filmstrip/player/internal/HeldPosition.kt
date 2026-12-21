package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlin.time.Duration

internal fun heldPosition(
  current: Duration,
  duration: Duration,
  frameRate: FrameRate,
  loopRange: TimeRange?,
  playing: Boolean,
): Duration {
  val nearest = seekLandingOf(current, duration, frameRate)
  if (!playing) return nearest
  val landing =
    if (nearest.inWholeMicroseconds < current.inWholeMicroseconds) {
      seekLandingOf(outputSlotTime(outputSlotOf(current, frameRate) + 1, frameRate), duration, frameRate)
    } else {
      nearest
    }
  val wrap = loopRange?.let { loopWrapOf(it, duration, frameRate) } ?: return landing
  val pastWrap = current >= wrap.at || outputSlotOf(landing, frameRate) > wrap.lastSlot
  return if (pastWrap) outputSlotTime(wrap.firstSlot, frameRate) else landing
}

internal fun ResolvedComposition.heldPosition(
  current: Duration,
  loopRange: TimeRange?,
  playing: Boolean,
): Duration = heldPosition(current, duration, frameRate, loopRange, playing)

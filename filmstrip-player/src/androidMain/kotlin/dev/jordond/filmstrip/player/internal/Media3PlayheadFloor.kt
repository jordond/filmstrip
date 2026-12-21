package dev.jordond.filmstrip.player.internal

import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class Media3PlayheadFloor(
  private val resting: () -> Duration?,
  private val playWanted: () -> Boolean,
) {
  @Volatile
  private var slot: Duration? = null

  @Volatile
  private var played = false

  @Volatile
  private var replay: Duration? = null

  fun read(
    clockMs: Long,
    clock: Duration,
  ): Duration {
    resting()?.let { rested ->
      slot = rested
      played = false
      return rested
    }
    val floor = slot ?: return clock
    if (!playWanted()) {
      if (!played || clockMs.milliseconds < floor) return floor
      clear()
      return clock
    }
    if (clockMs.milliseconds >= floor) slot = null
    return maxOf(clock, floor)
  }

  fun raiseTo(to: Duration) {
    slot = maxOf(slot ?: to, to)
    replay = to
  }

  fun replayed(): Duration? = replay

  fun played() {
    played = true
  }

  fun clear() {
    slot = null
    played = false
    replay = null
  }
}

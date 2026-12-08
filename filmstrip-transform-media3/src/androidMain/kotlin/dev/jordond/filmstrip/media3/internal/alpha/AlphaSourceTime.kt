package dev.jordond.filmstrip.media3.internal.alpha

import dev.jordond.filmstrip.media3.internal.CompositionClock
import kotlin.time.Duration

internal fun alphaSourceTimeUs(
  compositionUs: Long,
  clock: CompositionClock,
  trimStart: Duration,
): Long = trimStart.inWholeMicroseconds + clock.itemTimeUsOf(compositionUs)

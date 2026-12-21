package dev.jordond.filmstrip.internal

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal fun Duration.snapTo(grid: Duration): Duration {
  val gridMillis = grid.inWholeMilliseconds
  if (gridMillis <= 0L) return this
  val millis = inWholeMilliseconds
  return (millis - millis.mod(gridMillis)).milliseconds
}

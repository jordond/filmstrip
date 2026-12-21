package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.player.ShuttleEdge
import kotlin.time.Duration

internal const val MAX_SHUTTLE_RATE: Float = 32f

internal data class ShuttlePlayhead(
  val position: Duration,
  val edge: ShuttleEdge?,
)

internal fun shuttleRateOf(rate: Float): Float? =
  if (rate.isFinite() && rate != 0f) rate.coerceIn(-MAX_SHUTTLE_RATE, MAX_SHUTTLE_RATE) else null

internal fun shuttlePlayheadAt(
  origin: Duration,
  rate: Float,
  elapsed: Duration,
  bounds: ClosedRange<Duration>,
): ShuttlePlayhead {
  val travelled = origin.coerceIn(bounds.start, bounds.endInclusive) + elapsed * rate.toDouble()
  return when {
    rate > 0f && travelled >= bounds.endInclusive -> ShuttlePlayhead(bounds.endInclusive, ShuttleEdge.End)
    rate < 0f && travelled <= bounds.start -> ShuttlePlayhead(bounds.start, ShuttleEdge.Start)
    else -> ShuttlePlayhead(travelled, null)
  }
}

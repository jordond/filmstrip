package dev.jordond.filmstrip.media.remux

private const val NANOS: Long = 1_000_000_000L

internal fun nanosToTicks(
  nanos: Long,
  timescale: Long,
): Long {
  if (nanos == Long.MIN_VALUE) malformedRemux("a time past the limit")
  val magnitude = if (nanos < 0) -nanos else nanos
  val seconds = magnitude / NANOS
  if (seconds > Long.MAX_VALUE / timescale - 1) malformedRemux("a time past the limit")
  val ticks = seconds * timescale + ((magnitude % NANOS) * timescale + NANOS / 2) / NANOS
  return if (nanos < 0) -ticks else ticks
}

internal fun divideNearest(
  value: Long,
  count: Int,
): Long = (value + count / 2) / count

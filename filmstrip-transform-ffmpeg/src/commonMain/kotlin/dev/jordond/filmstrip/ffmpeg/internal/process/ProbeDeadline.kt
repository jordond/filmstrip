package dev.jordond.filmstrip.ffmpeg.internal.process

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.transform.internal.PROBE_DEADLINE_BASE
import kotlin.time.Duration

internal fun probeDeadline(window: Duration = Duration.ZERO): Duration =
  PROBE_DEADLINE_BASE + window.coerceAtLeast(Duration.ZERO) * PROBE_DEADLINE_WINDOW_FRACTION

internal fun probeExpiredReason(
  tool: String,
  deadline: Duration,
): String = "`$tool` was still running after $deadline and was stopped before it finished reading."

internal sealed interface ProbeAnswer<out T> {
  class Answered<T>(
    val value: T,
  ) : ProbeAnswer<T>

  class Expired(
    val operation: String,
    val deadline: Duration,
    val reason: String,
  ) : ProbeAnswer<Nothing> {
    fun timedOut(): FilmstripError.TimedOut = FilmstripError.TimedOut(operation, deadline, reason)
  }
}

internal const val PROBE_DEADLINE_WINDOW_FRACTION: Double = 0.01

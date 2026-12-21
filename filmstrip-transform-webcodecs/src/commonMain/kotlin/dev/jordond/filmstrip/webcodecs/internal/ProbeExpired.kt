package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.FilmstripError
import kotlin.time.Duration

internal class ProbeExpired(
  val error: FilmstripError.TimedOut,
) : RuntimeException(error.message)

internal fun probeTimedOut(
  operation: String,
  deadline: Duration,
): FilmstripError.TimedOut =
  FilmstripError.TimedOut(operation, deadline, "The $operation was still waiting after $deadline and was stopped.")

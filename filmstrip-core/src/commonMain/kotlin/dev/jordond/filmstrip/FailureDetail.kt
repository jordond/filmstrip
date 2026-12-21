package dev.jordond.filmstrip

/**
 * Describes this throwable for an error message: its class and message, then each cause under it, each followed by its
 * top few stack frames.
 *
 * A throwable with no message still names its class and where it was thrown, so a wrapper that catches anything keeps
 * what a debugger would show. Frames are capped per throwable whatever form the target prints them in.
 */
@InternalFilmstripApi
public fun Throwable.failureDetail(): String {
  val seen = mutableListOf<Throwable>()
  return generateSequence(this) { it.cause }
    .takeWhile { throwable -> seen.none { it === throwable }.also { seen += throwable } }
    .mapIndexed { depth, throwable ->
      val header = throwable.toString()
      val frames =
        throwable
          .stackTraceToString()
          .removePrefix(header)
          .lineSequence()
          .map { it.trim() }
          .takeWhile { !it.startsWith(CAUSED_BY) && !it.startsWith(SUPPRESSED) }
          .filter { it.isNotEmpty() && !it.startsWith(ELIDED) }
          .take(FAILURE_FRAMES)
          .map { "$FRAME_INDENT$it" }
      (sequenceOf(if (depth == 0) header else "$CAUSED_BY $header") + frames).joinToString("\n")
    }.joinToString("\n")
}

internal val FAILURE_FRAMES: Int = 8

private const val CAUSED_BY = "Caused by:"
private const val SUPPRESSED = "Suppressed:"
private const val ELIDED = "..."
private const val FRAME_INDENT = "    "

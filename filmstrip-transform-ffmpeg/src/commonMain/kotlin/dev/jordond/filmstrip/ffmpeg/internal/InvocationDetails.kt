package dev.jordond.filmstrip.ffmpeg.internal

import dev.jordond.filmstrip.diagnostics.DiagnosticEvent.Detail

/**
 * What a run reports about its command, and why it draws a look's map with its own graph when it does.
 *
 * An export and a preview both report their command through this.
 */
internal fun invocationDetails(
  command: List<String>,
  fallback: String?,
): Map<String, String> =
  buildMap {
    put(Detail.COMMAND, command.joinToString(" "))
    fallback?.let { put(Detail.REASON, it) }
  }

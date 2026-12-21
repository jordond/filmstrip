package dev.jordond.filmstrip.ffmpeg.internal

import dev.jordond.filmstrip.diagnostics.DiagnosticEvent.Detail

internal fun invocationDetails(
  command: List<String>,
  fallback: String?,
): Map<String, String> =
  buildMap {
    put(Detail.COMMAND, command.joinToString(" "))
    fallback?.let { put(Detail.REASON, it) }
  }

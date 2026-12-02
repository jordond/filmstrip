package dev.jordond.filmstrip.ffmpeg.internal.lowering

private const val OPTION_ESCAPED = "\\':"
private const val GRAPH_ESCAPED = "\\'[],;"

internal fun escapeFilterValue(value: String): String = value.escaping(OPTION_ESCAPED).escaping(GRAPH_ESCAPED)

private fun String.escaping(special: String): String =
  buildString(length) {
    this@escaping.forEach { character ->
      if (character in special) append('\\')
      append(character)
    }
  }

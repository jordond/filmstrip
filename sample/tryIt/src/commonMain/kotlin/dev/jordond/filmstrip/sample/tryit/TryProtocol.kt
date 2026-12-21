package dev.jordond.filmstrip.sample.tryit

import kotlin.time.Duration

internal sealed interface Control {
  data class SetSteps(
    val steps: Steps,
  ) : Control

  data object Export : Control

  data object Save : Control

  data object Cancel : Control

  data object Retry : Control
}

internal data class TryStatus(
  val position: Duration = Duration.ZERO,
  val duration: Duration? = null,
  val trimRange: OpenEndRange<Duration>? = null,
  val export: ExportState = ExportState.Idle,
  val exportRefusal: String? = null,
  val error: String? = null,
  val awaitingTap: Boolean = false,
)

internal interface WireFields {
  fun string(name: String): String?

  fun boolean(name: String): Boolean?
}

internal const val MAX_WIRE_CHARS: Int = 4096

internal fun controlOf(fields: WireFields): Control? {
  if (fields.string("type") != "control") return null
  return when (fields.string("name")) {
    "steps" -> fields.steps()?.let(Control::SetSteps)
    "export" -> Control.Export
    "save" -> Control.Save
    "cancel" -> Control.Cancel
    "retry" -> Control.Retry
    else -> null
  }
}

private fun WireFields.steps(): Steps? {
  val trim = boolean("trim") ?: return null
  val grade = boolean("grade") ?: return null
  val title = boolean("title") ?: return null
  return Steps(trim, grade, title)
}

internal fun encodeReady(): String = """{"type":"ready"}"""

internal fun encodeStatus(status: TryStatus): String =
  buildString {
    append("""{"type":"status","positionMs":""").append(status.position.inWholeMilliseconds)
    append(""","durationMs":""").append(status.duration?.inWholeMilliseconds?.toString() ?: "null")
    append(""","trimRange":""").append(status.trimRange?.let(::encodeRange) ?: "null")
    append(""","export":""").append(encodeExport(status.export))
    append(""","exportRefusal":""").append(status.exportRefusal?.let(::jsonString) ?: "null")
    append(""","error":""").append(status.error?.let(::jsonString) ?: "null")
    append(""","awaitingTap":""").append(status.awaitingTap)
    append('}')
  }

private fun encodeRange(range: OpenEndRange<Duration>): String =
  """{"startMs":${range.start.inWholeMilliseconds},"endMs":${range.endExclusive.inWholeMilliseconds}}"""

private fun encodeExport(export: ExportState): String =
  when (export) {
    ExportState.Idle -> """{"state":"idle"}"""
    is ExportState.Running -> """{"state":"running","fraction":${export.fraction}}"""
    is ExportState.Done -> """{"state":"done"}"""
  }

private fun jsonString(text: String): String =
  buildString {
    append('"')
    text.forEach { char ->
      when {
        char == '"' -> append("\\\"")
        char == '\\' -> append("\\\\")
        char == '\n' -> append("\\n")
        char < ' ' -> append("\\u").append(char.code.toString(16).padStart(4, '0'))
        else -> append(char)
      }
    }
    append('"')
  }

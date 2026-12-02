package dev.jordond.filmstrip.sample.playground

import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

internal enum class CodeKind { Frame, Call, Value, Comment }

internal data class CodePart(
  val text: String,
  val kind: CodeKind,
)

internal fun codeText(lines: List<List<CodePart>>): String =
  lines.joinToString("\n") { line -> line.joinToString("") { it.text } }

internal fun floatLiteral(value: Float): String {
  val hundredths = (value * 100).roundToInt()
  val whole = abs(hundredths) / 100
  val fraction = abs(hundredths) % 100
  val sign = if (hundredths < 0) "-" else ""
  val decimals =
    when {
      fraction == 0 -> ""
      fraction % 10 == 0 -> ".${fraction / 10}"
      fraction < 10 -> ".0$fraction"
      else -> ".$fraction"
    }
  return "$sign$whole${decimals}f"
}

internal fun roundToHundredths(value: Float): Float = round(value * 100) / 100

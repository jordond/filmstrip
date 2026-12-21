@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.style.FontWeight
import dev.jordond.filmstrip.style.TextAlignment
import dev.jordond.filmstrip.style.TextStyle
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.ceil
import kotlin.math.floor

internal class LaidOutText(
  val size: Size,
  val samples: ShortArray,
  val lines: List<String>,
  val capHeight: Float,
  val font: String,
)

internal fun rasterizeText(
  text: String,
  style: TextStyle,
  frame: Size,
  maxSide: Int,
  ceiling: Long = PICTURE_PEAK_CEILING,
  tileSide: Int = TEXT_TILE_SIDE,
): TextRaster<LaidOutText> {
  val measured = measuredText(text, style, frame) ?: return TextRaster.Empty
  val (font, lines, inks, metrics) = measured
  val advance = measured.advance
  val block = measured.width

  val padding = style.platePaddingOn(frame)
  val firstBaseline = padding + metrics.fontBoundingBoxAscent
  val reachUp = inks.maxOf { it.ascent }
  val reachDown = inks.maxOf { it.descent }
  val wide = plateSide(block, padding)
  val tall = plateSide(measured.height, padding)
  val coverage =
    when (
      val drawn =
        textCoverage(wide, tall, style.color.argb, maxSide, ceiling, tileSide) { context, tile ->
          context.font = font
          context.textBaseline = ALPHABETIC
          for (index in linesInTile(tile.top, tile.bottom, firstBaseline, advance, reachUp, reachDown, lines.size)) {
            val ink = inks[index]
            val x = padding + style.alignment.offset(block - ink.width)
            val y = firstBaseline + index * advance
            if (tile.meets(ink, x, y)) context.fillText(lines[index], x, y)
          }
        }
    ) {
      is TextRaster.Drawn -> drawn.pixels
      is TextRaster.Refused -> return drawn
    }

  val size = Size(wide.toInt(), tall.toInt())
  val samples =
    allocatedOrNull { ShortArray(coverage.size) }
      ?: return TextRaster.Refused(textAllocationFailed(size.width, size.height))
  platedSamples(coverage, style.color.argb, style.backgroundColor?.argb, samples)
  return TextRaster.Drawn(LaidOutText(size, samples, lines, metrics.actualBoundingBoxAscent.toFloat(), font))
}

internal data class MeasuredText(
  val font: String,
  val lines: List<String>,
  val inks: List<InkBox>,
  val metrics: TextMetrics,
  val width: Long,
  val height: Long,
) {
  val advance: Double get() = metrics.fontBoundingBoxAscent + metrics.fontBoundingBoxDescent
}

internal fun measuredText(
  text: String,
  style: TextStyle,
  frame: Size,
): MeasuredText? {
  if (text.isEmpty() || frame.width <= 0 || frame.height <= 0) return null
  val measure = OffscreenCanvas(1, 1).getContext(CONTEXT_2D) ?: return null

  val family = familyOf(style)
  measure.textBaseline = ALPHABETIC
  measure.font = fontOf(style.weight, CAP_PROBE_SIZE, family)
  val probed = measure.measureText(CAP_PROBE).actualBoundingBoxAscent.toFloat()
  val cap = style.capHeightOn(frame)
  val font = fontOf(style.weight, if (probed > 0f) CAP_PROBE_SIZE * cap / probed else cap, family)
  measure.font = font

  val lines = wrapLines(text, style.wrapWidthOn(frame)) { measure.measureText(it).width }
  val inks = lines.map { InkBox(measure.measureText(it)) }
  val metrics = measure.measureText(CAP_PROBE)
  val width = ceil(inks.maxOf { it.width }).toLong().coerceAtLeast(1)
  val height = ceil((metrics.fontBoundingBoxAscent + metrics.fontBoundingBoxDescent) * lines.size).toLong()
  return MeasuredText(font, lines, inks, metrics, width, height).takeIf { height > 0 }
}

internal class InkBox(
  metrics: TextMetrics,
) {
  val width = metrics.width
  val left = metrics.actualBoundingBoxLeft
  val right = metrics.actualBoundingBoxRight
  val ascent = metrics.actualBoundingBoxAscent
  val descent = metrics.actualBoundingBoxDescent
}

internal const val INK_MARGIN: Double = 2.0

internal fun linesInTile(
  top: Int,
  bottom: Int,
  firstBaseline: Double,
  advance: Double,
  reachUp: Double,
  reachDown: Double,
  count: Int,
): IntRange {
  if (count <= 0) return IntRange.EMPTY
  if (advance <= 0.0) return 0 until count
  val first = ceil((top - reachDown - INK_MARGIN - firstBaseline) / advance).coerceIn(0.0, count.toDouble())
  val last = floor((bottom + reachUp + INK_MARGIN - firstBaseline) / advance).coerceIn(-1.0, count - 1.0)
  return first.toInt()..last.toInt()
}

internal fun wrapLines(
  text: String,
  width: Int,
  measure: (String) -> Double,
): List<String> {
  val lines = mutableListOf<String>()
  for (paragraph in text.split('\n')) {
    var line = ""
    for (word in paragraph.split(' ')) {
      val joined = if (line.isEmpty()) word else "$line $word"
      if (measure(joined) <= width) {
        line = joined
        continue
      }
      if (line.isNotEmpty()) lines += line
      line = word
      if (measure(word) <= width) continue

      line = ""
      for (grapheme in graphemesOf(word)) {
        if (line.isNotEmpty() && measure(line + grapheme) > width) {
          lines += line
          line = grapheme
        } else {
          line += grapheme
        }
      }
    }
    lines += line
  }
  return lines
}

internal fun fontOf(
  weight: FontWeight,
  size: Float,
  family: String,
): String = "${weight.cssWeight()} ${plainDecimalOf(size)}px $family"

internal fun plainDecimalOf(value: Float): String {
  val written = value.toString()
  val exponentAt = written.indexOfFirst { it == 'e' || it == 'E' }
  if (exponentAt < 0) return written
  val mantissa = written.substring(0, exponentAt)
  val sign = if (mantissa.startsWith('-')) "-" else ""
  val unsigned = mantissa.removePrefix("-")
  val digits = unsigned.replace(".", "")
  val point = (unsigned.indexOf('.').takeIf { it >= 0 } ?: unsigned.length) + written.substring(exponentAt + 1).toInt()
  val plain =
    when {
      point <= 0 -> "0." + "0".repeat(-point) + digits
      point >= digits.length -> digits + "0".repeat(point - digits.length)
      else -> digits.substring(0, point) + "." + digits.substring(point)
    }
  return sign + plain
}

internal fun familyOf(style: TextStyle): String {
  val family = style.resolvedFontFamily ?: return DEFAULT_FAMILY
  return "${cssStringOf(family)}, $DEFAULT_FAMILY"
}

private fun TextTile.meets(
  ink: InkBox,
  x: Double,
  y: Double,
): Boolean =
  x + ink.right + INK_MARGIN > left &&
    x - ink.left - INK_MARGIN < right &&
    y + ink.descent + INK_MARGIN > top &&
    y - ink.ascent - INK_MARGIN < bottom

private fun graphemesOf(word: String): List<String> {
  val segments = Segmenter().segment(word)
  val graphemes = mutableListOf<String>()
  var index = 0
  while (index < word.length) {
    val grapheme = segments.containing(index)?.segment?.takeIf { it.isNotEmpty() } ?: word.substring(index, index + 1)
    graphemes += grapheme
    index += grapheme.length
  }
  return graphemes
}

private fun cssStringOf(value: String): String =
  buildString {
    append('"')
    value.forEach { char ->
      when {
        char == '\\' || char == '"' -> append('\\').append(char)
        char < ' ' || char == DELETE -> append('\\').append(char.code.toString(HEX)).append(' ')
        else -> append(char)
      }
    }
    append('"')
  }

private fun FontWeight.cssWeight(): Int =
  when (this) {
    FontWeight.Regular -> 400
    FontWeight.Medium -> 500
    FontWeight.Bold -> 700
  }

private fun TextAlignment.offset(slack: Double): Double =
  when (this) {
    TextAlignment.Start -> 0.0
    TextAlignment.Center -> slack / 2
    TextAlignment.End -> slack
  }

private const val CAP_PROBE = "H"

private const val ALPHABETIC = "alphabetic"
private const val DEFAULT_FAMILY = "system-ui, sans-serif"
private const val DELETE = '\u007F'
private const val HEX = 16

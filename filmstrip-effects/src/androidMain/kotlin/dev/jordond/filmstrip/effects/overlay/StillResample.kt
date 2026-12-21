package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal fun resampleStraight(
  argb: IntArray,
  from: Size,
  to: Size,
): IntArray {
  val columns = spansOf(from.width, to.width)
  val rows = spansOf(from.height, to.height)
  val out = IntArray(to.width * to.height)
  for (y in 0 until to.height) {
    val row = rows[y]
    for (x in 0 until to.width) {
      val column = columns[x]
      var alpha = 0.0
      var red = 0.0
      var green = 0.0
      var blue = 0.0
      var area = 0.0
      for (r in row.weights.indices) {
        val base = (row.first + r) * from.width + column.first
        for (c in column.weights.indices) {
          val weight = row.weights[r] * column.weights[c]
          val pixel = argb[base + c]
          val covered = weight * (pixel ushr 24)
          area += weight
          alpha += covered
          red += covered * ((pixel shr 16) and 0xFF)
          green += covered * ((pixel shr 8) and 0xFF)
          blue += covered * (pixel and 0xFF)
        }
      }
      out[y * to.width + x] =
        if (alpha == 0.0) {
          0
        } else {
          (channel(alpha / area) shl 24) or (channel(red / alpha) shl 16) or (channel(green / alpha) shl 8) or
            channel(blue / alpha)
        }
    }
  }
  return out
}

private fun channel(value: Double): Int = value.roundToInt().coerceIn(0, 255)

private class Span(
  val first: Int,
  val weights: DoubleArray,
)

private fun spansOf(
  from: Int,
  to: Int,
): List<Span> {
  val ratio = from.toDouble() / to
  return List(to) { index ->
    val start = index * ratio
    val end = min((index + 1) * ratio, from.toDouble())
    val first = floor(start).toInt()
    val last = max(first, (ceil(end) - 1).toInt())
    Span(
      first,
      DoubleArray(last - first + 1) { at -> min(end, first + at + 1.0) - max(start, (first + at).toDouble()) },
    )
  }
}

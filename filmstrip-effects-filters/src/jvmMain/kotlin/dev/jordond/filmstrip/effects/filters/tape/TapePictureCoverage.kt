package dev.jordond.filmstrip.effects.filters.tape

import dev.jordond.filmstrip.geometry.NormalizedRect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

internal sealed interface Coverage {
  data object Opaque : Coverage

  data object Anywhere : Coverage

  class Edges(
    val cores: List<Span>,
    val edges: List<Int>,
  ) : Coverage {
    fun edgesIn(index: Int): List<Int> = edges.filter { it >= cores[index].from && it <= cores[index].to }

    fun pieces(width: Int): List<Piece> {
      val pieces = mutableListOf<Piece>()
      var at = 0
      cores.forEachIndexed { index, core ->
        if (core.from > at) pieces += Piece(Span(at, core.from), null)
        pieces += Piece(core, index)
        at = core.to
      }
      if (at < width) pieces += Piece(Span(at, width), null)
      return pieces
    }
  }

  class Span(
    val from: Int,
    val to: Int,
  ) {
    val width: Int get() = to - from
  }

  class Piece(
    val span: Span,
    val core: Int?,
  )
}

internal fun coverageOf(
  opaque: NormalizedRect?,
  width: Int,
  reach: Int,
): Coverage {
  if (opaque == null) return Coverage.Anywhere
  val left = floor(opaque.left * width).toInt().coerceIn(0, width)
  val right = ceil(opaque.right * width).toInt().coerceIn(0, width)
  val edges = listOfNotNull(left.takeIf { it >= 1 && it < width }, right.takeIf { width - it >= 1 && it > 0 })
  if (edges.isEmpty()) return Coverage.Opaque
  val spans = edges.map { Coverage.Span(max(0, evenDown(it - reach)), min(width, evenUp(it + reach, width))) }
  val merged = mutableListOf<Coverage.Span>()
  spans.sortedBy { it.from }.forEach { span ->
    val last = merged.lastOrNull()
    if (last != null && span.from <= last.to) {
      merged[merged.lastIndex] = Coverage.Span(last.from, max(last.to, span.to))
    } else {
      merged += span
    }
  }
  val all = merged.singleOrNull()?.let { it.from == 0 && it.to == width } ?: false
  return if (all) Coverage.Anywhere else Coverage.Edges(merged, edges.sorted())
}

internal fun edgeReach(
  params: TapePictureParams,
  width: Int,
): Int = ceil(params.widestReach * width).toInt() + EDGE_ROOM

internal fun tapReach(
  params: TapePictureParams,
  width: Int,
  chroma: Boolean,
): Int {
  val blur =
    if (chroma) {
      params.chromaSigma * CHROMA_TAP_STEP * CHROMA_TAPS
    } else {
      params.wideSigma * LUMA_TAP_STEP * LUMA_TAPS
    }
  return ceil(blur * width).toInt() + EDGE_ROOM
}

internal fun edgeWindow(
  core: Coverage.Span,
  edges: List<Int>,
  width: Int,
  params: TapePictureParams,
): Coverage.Span {
  val reads = 2 * max(tapReach(params, width, false), tapReach(params, width, true)) + EDGE_ROOM
  val from = min(core.from, edges.min() - reads)
  val to = max(core.to, edges.max() + reads)
  return Coverage.Span(max(0, evenDown(from)), min(width, evenUp(to, width)))
}

private fun evenDown(column: Int): Int = column - column % 2

private fun evenUp(
  column: Int,
  width: Int,
): Int = if (column >= width) width else column + column % 2

private const val EDGE_ROOM = 4

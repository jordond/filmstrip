package dev.jordond.filmstrip.effects.filters.tape

import dev.jordond.filmstrip.effect.FilterBranch
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.exactCrop
import kotlin.math.ceil

internal class TapePictureEdgeReads(
  private val nodes: TapePictureExpressions,
  private val params: TapePictureParams,
  private val width: Int,
) {
  private val figures = nodes.figures
  private val lumaReach = tapReach(params, width, chroma = false)
  private val chromaReach = tapReach(params, width, chroma = true) / 2.0 + EDGE_CHROMA_ROOM

  fun branches(
    coverage: Coverage.Edges,
    frame: String,
    base: String,
    into: String,
    height: Int,
  ): List<FilterBranch> {
    val pieces = coverage.pieces(width)
    val cut = { span: Coverage.Span ->
      exactCrop(span.width, height, span.from)
    }
    val lays =
      pieces.flatMapIndexed { at, piece ->
        val index = piece.core
        if (index == null) {
          listOf(FilterBranch(listOf("$base$at"), listOf(cut(piece.span)), listOf("piece$at")))
        } else {
          val edges = coverage.edgesIn(index)
          val window = edgeWindow(piece.span, edges, width, params)
          listOf(
            FilterBranch(listOf("$base$at"), listOf(cut(piece.span)), listOf("base$index")),
            FilterBranch(
              listOf("$frame$index"),
              listOf(
                cut(window),
                read(window.from, edges),
                cut(
                  Coverage.Span(
                    piece.span.from - window.from,
                    piece.span.to - window.from,
                  ),
                ),
              ),
              listOf("exact$index"),
            ),
            FilterBranch(
              listOf("$frame${index}Mask"),
              listOf(cut(piece.span), mask(piece.span.from, edges)),
              listOf("mask$index"),
            ),
            FilterBranch(
              listOf("base$index", "exact$index", "mask$index"),
              listOf(FilterNode("maskedmerge", "planes" to "$MERGED_PLANES")),
              listOf("piece$at"),
            ),
          )
        }
      }
    val fanOut = FilterBranch(listOf(base), emptyList(), pieces.indices.map { "$base$it" })
    val joined =
      FilterBranch(
        pieces.indices.map { "piece$it" },
        listOf(FilterNode("hstack", "inputs" to "${pieces.size}")),
        listOf(into),
      )
    return listOf(fanOut) + lays + joined
  }

  fun reads(
    coverage: Coverage.Edges,
    frame: String,
  ): List<String> = coverage.cores.indices.flatMap { listOf("$frame$it", "$frame${it}Mask") }

  fun everywhere(): FilterNode = read(0, null)

  private fun read(
    origin: Int,
    edges: List<Int>?,
  ): FilterNode {
    val luma = Plane(1.0, origin, LUMA_BLACK, { "lum($it,Y)" }, { "alpha($it,Y)" })
    val chroma = { name: String ->
      Plane(CHROMA_SCALE, origin / 2, CHROMA_ZERO, { "$name($it,Y)" }, ::meanAlpha)
    }
    return FilterNode(
      "geq",
      "lum" to "${nodes.shiftOpening(lumaShift())};if(${near(origin, edges, 1.0)},${lumaTaps(luma)},0)",
      "cb" to
        "${nodes.shiftOpening(
          chromaShift(),
        )};if(${near(origin / 2, edges, CHROMA_SCALE)},${chromaTaps(chroma("cb"))},0)",
      "cr" to
        "${nodes.shiftOpening(
          chromaShift(),
        )};if(${near(origin / 2, edges, CHROMA_SCALE)},${chromaTaps(chroma("cr"))},0)",
      "a" to
        if (edges ==
          null
        ) {
          "${nodes.shiftOpening(lumaShift())};0.5+alpha(clip(X+$origin-ld(7),0,${width - 1}),Y)"
        } else {
          "0"
        },
    )
  }

  private fun mask(
    origin: Int,
    edges: List<Int>,
  ): FilterNode {
    val luma = "${nodes.shiftOpening(lumaShift())};255*gt(${near(origin, edges, 1.0)},0)"
    val chroma = "${nodes.shiftOpening(chromaShift())};255*gt(${near(origin / 2, edges, CHROMA_SCALE)},0)"
    return FilterNode("geq", "lum" to luma, "cb" to chroma, "cr" to chroma, "a" to "255")
  }

  private fun near(
    origin: Int,
    edges: List<Int>?,
    scale: Double,
  ): String {
    if (edges == null) return "1"
    val reach = if (scale == 1.0) lumaReach.toDouble() else chromaReach
    return edges.joinToString("+") { "lte(abs(X+$origin-ld(7)-${it * scale}),$reach)" }
  }

  private fun lumaShift() = "st(7,ld(8)*$width)"

  private fun chromaShift() = "st(7,(ld(8)+${figures.linear(OPENING_LEVEL) { chromaShift }})*$width*$CHROMA_SCALE)"

  private fun lumaTaps(plane: Plane): String {
    val near = taps(plane, lumaSigma(), LUMA_TAPS, LUMA_TAP_STEP, 6)
    val far = taps(plane, wideSigma(), LUMA_TAPS, LUMA_TAP_STEP, 9)
    val sum = TapePictureSignal.tapSum(LUMA_TAPS, LUMA_TAP_STEP)
    val gain = figures.linear(PIXEL_LEVEL) { haloGain }
    return "$near;$far;st(6,ld(6)/$sum);st(9,ld(9)/$sum);max(0,0.5+ld(6)+$gain*(ld(6)-ld(9)))"
  }

  private fun chromaTaps(plane: Plane): String =
    "${taps(plane, chromaSigma(), CHROMA_TAPS, CHROMA_TAP_STEP, 6)};" +
      "0.5+ld(6)/${TapePictureSignal.tapSum(CHROMA_TAPS, CHROMA_TAP_STEP)}"

  private fun lumaSigma(): Sigma =
    if (figures.moves) {
      Sigma.Moving(
        figures.linear(PIXEL_LEVEL) {
          lumaSigma
        },
      )
    } else {
      Sigma.Fixed(params.lumaSigma)
    }

  private fun chromaSigma(): Sigma =
    if (figures.moves) Sigma.Moving(figures.linear(PIXEL_LEVEL) { chromaSigma }) else Sigma.Fixed(params.chromaSigma)

  private fun wideSigma(): Sigma =
    if (figures.moves) {
      val luma = figures.linear(PIXEL_LEVEL) { lumaSigma }
      Sigma.Moving("sqrt($luma*$luma+${HALO_SIGMA * HALO_SIGMA})")
    } else {
      Sigma.Fixed(params.wideSigma)
    }

  private fun taps(
    plane: Plane,
    sigma: Sigma,
    count: Int,
    step: Double,
    sum: Int,
  ): String {
    val reads = mutableListOf("st($sum,0)", tap(plane, "0.0", sum, 1.0))
    for (index in 1..count) {
      val offset = sigma.offset(index, step, width, plane.scale)
      val weight = TapePictureSignal.tapWeight(index, step)
      reads += tap(plane, offset, sum, weight)
      reads += tap(plane, sigma.opposite(offset), sum, weight)
    }
    return reads.joinToString(";")
  }

  private fun tap(
    plane: Plane,
    offset: String,
    sum: Int,
    weight: Double,
  ): String {
    val picture = width * plane.scale
    val last = ceil(picture) - 1
    val first = "clip(ld(3),0,$last)-${plane.origin}"
    val second = "clip(ld(3)+1,0,$last)-${plane.origin}"
    val black = plane.black
    return listOf(
      "st(1,X+${plane.origin}-ld(7)+($offset))",
      "st(2,clip((ld(1)+0.5)/${plane.scale}+0.5,0,1)*clip($width-(ld(1)+0.5)/${plane.scale}+0.5,0,1))",
      "st(1,clip(ld(1),-0.5,${picture - 0.5}))",
      "st(3,floor(ld(1)))",
      "st(1,ld(1)-ld(3))",
      "st(4,(1-ld(1))*${plane.alphaAt(first)})",
      "st(5,ld(1)*${plane.alphaAt(second)})",
      "st(1,ld(4)+ld(5))",
      "st(8,$black+(if(gt(ld(1),0),(${plane.valueAt(
        first,
      )}*ld(4)+${plane.valueAt(second)}*ld(5))/ld(1),$black)-$black)*ld(2))",
      "st($sum,ld($sum)+$weight*ld(8))",
    ).joinToString("+", "(", ")*0")
  }

  private fun meanAlpha(column: String): String =
    "(alpha(2*($column),2*Y)+alpha(2*($column)+1,2*Y)+alpha(2*($column),2*Y+1)+alpha(2*($column)+1,2*Y+1))/4"

  private sealed interface Sigma {
    fun offset(
      index: Int,
      step: Double,
      width: Int,
      scale: Double,
    ): String

    fun opposite(offset: String): String

    class Fixed(
      private val sigma: Double,
    ) : Sigma {
      override fun offset(
        index: Int,
        step: Double,
        width: Int,
        scale: Double,
      ): String = (index * step * sigma * width * scale).toString()

      override fun opposite(offset: String): String = (-offset.toDouble()).toString()
    }

    class Moving(
      private val sigma: String,
    ) : Sigma {
      override fun offset(
        index: Int,
        step: Double,
        width: Int,
        scale: Double,
      ): String = "(${index * step * width * scale}*$sigma)"

      override fun opposite(offset: String): String = "-$offset"
    }
  }

  private class Plane(
    val scale: Double,
    val origin: Int,
    val black: Int,
    val valueAt: (String) -> String,
    val alphaAt: (String) -> String,
  )

  private companion object {
    const val CHROMA_SCALE = 0.5
    const val EDGE_CHROMA_ROOM = 4
    const val MERGED_PLANES = 7

    const val OPENING_LEVEL = "ld(9)"
    const val PIXEL_LEVEL = "ld(0)"
  }
}

package dev.jordond.filmstrip.effects.filters.bloom

import dev.jordond.filmstrip.effect.FilterBranch
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effects.RgbRoundTrip
import dev.jordond.filmstrip.effects.filters.internal.GlowField
import dev.jordond.filmstrip.effects.filters.internal.GlowGraph
import dev.jordond.filmstrip.effects.filters.internal.KB
import dev.jordond.filmstrip.effects.filters.internal.KR
import dev.jordond.filmstrip.effects.filters.internal.RGB_FORMAT
import dev.jordond.filmstrip.effects.filters.internal.WIDE_FORMAT
import dev.jordond.filmstrip.geometry.Size

internal fun bloomFragment(
  bloom: Bloom,
  frame: Size,
): FilterFragment {
  val params = BloomParams.of(bloom)
  val plan = GlowField.blurPlan(params.sigma, frame.width)
  val toCodes =
    listOf(
      FilterNode("format", "pix_fmts" to WIDE_FORMAT),
      RgbRoundTrip.toCodeStarts(),
      FilterNode("format", "pix_fmts" to RGB_FORMAT),
    ) + RgbRoundTrip.toCodes()
  val opening =
    listOf(
      FilterBranch(listOf(FilterBranch.INPUT), RgbRoundTrip.opening() + RgbRoundTrip.toRgb(), listOf("rgb")),
      FilterBranch(listOf("rgb"), emptyList(), listOf("narrow", "far")),
      FilterBranch(listOf("narrow"), listOf(FilterNode("format", "pix_fmts" to WIDE_FORMAT)), listOf("near")),
    )
  return FilterFragment(
    branches =
      opening +
        GlowGraph.light(plan, frame, BloomExpressions.response(params), "far", "glow") +
        GlowGraph.screened("near", "glow", listOf(GlowGraph.maskOf(params.gain)), toCodes, "bloomed"),
  )
}

internal object BloomExpressions {
  fun response(params: BloomParams): FilterNode {
    val luma = "($KR*r(X,Y)+${1.0 - KR - KB}*g(X,Y)+$KB*b(X,Y))/$FULL_SCALE"
    val t = "clip(($luma-${params.threshold})/${params.kneeEnd - params.threshold},0,1)"
    val kept = { plane: String -> "st(0,$t);0.5+$plane(X,Y)*ld(0)*ld(0)*(3-2*ld(0))" }
    return FilterNode("geq", "r" to kept("r"), "g" to kept("g"), "b" to kept("b"))
  }

  private const val FULL_SCALE = 255
}

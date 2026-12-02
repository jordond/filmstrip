package dev.jordond.filmstrip.effects.filters.tape

import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterNode

internal class TapePictureRampNodes(
  private val figures: TapePictureFigures,
  private val nodes: TapePictureExpressions,
  private val width: Int,
) {
  private val tick = tickExpression("t")

  fun before(node: FilterNode): FilterNode = node.switchedOn(figures.before(tick))

  fun during(node: FilterNode): FilterNode = node.switchedOn(figures.during(tick))

  fun after(node: FilterNode): FilterNode = node.switchedOn(figures.after(tick))

  fun outside(node: FilterNode): FilterNode = node.switchedOn("not(${figures.during(tick)})")

  fun blur(): FilterNode {
    val level = figures.levelAt("ld(2)")
    val unit = figures.unit
    val open = { more: List<String> ->
      "if(X,0,st(2,${tickExpression("T")});st(9,$level)${more.joinToString("") { ";$it" }})"
    }
    val lumaSigma = "(${unit.lumaSigma}*ld(9))"
    val wide = "sqrt($lumaSigma*$lumaSigma+${HALO_SIGMA * HALO_SIGMA})"
    val luma =
      "${open(listOf("st(8,$wide)"))};st(6,${taps(1.0, lumaSigma, LUMA_TAPS, LUMA_TAP_STEP)});" +
        "st(7,${taps(1.0, "ld(8)", LUMA_TAPS, LUMA_TAP_STEP)});" +
        "max(0,0.5+ld(6)+${figures.linear("ld(9)") { haloGain }}*(ld(6)-ld(7)))"
    val chroma = { plane: String ->
      val sigma = "(${unit.chromaSigma}*ld(9))"
      "${open(emptyList())};0.5+${taps(CHROMA_SCALE, sigma, CHROMA_TAPS, CHROMA_TAP_STEP, plane)}"
    }
    return FilterNode(
      "geq",
      "lum" to luma,
      "cb" to chroma("cb"),
      "cr" to chroma("cr"),
      "a" to "alpha(X,Y)",
    )
  }

  fun grade(stopsWithFrame: Boolean = false): FilterNode {
    val open = "if(X,0,st(0,${figures.levelAt(tickExpression("T"))}))"
    val level = "ld(0)"
    val lift = figures.linear(level) { lift }
    val desaturation = figures.linear(level) { desaturation }
    val noise = "(B-$MID_SCALE)/${nodes.lumaGrainScale}*$level"
    val luma = "$open;clip(0.5+$LUMA_BLACK+$LUMA_CODES*$lift+(A+$noise-$LUMA_BLACK)*(1-$lift),0,$FULL_SCALE)"
    val chromaNoise = "(B-$MID_SCALE)/${nodes.chromaGrainScale}*$level"
    val chroma = "$open;clip(0.5+$CHROMA_ZERO+(A-$CHROMA_ZERO+$chromaNoise)*(1-$desaturation),0,$FULL_SCALE)"
    val planes = listOf("c0_expr" to luma, "c1_expr" to chroma, "c2_expr" to chroma, "c3_expr" to "A")
    val options = if (stopsWithFrame) listOf("shortest" to "1") + planes else planes
    return FilterNode("blend", *options.toTypedArray())
  }

  fun idle(node: FilterNode): FilterNode {
    if (node.name !in DRAWING) return node
    val running = "lt($tick,${checkNotNull(figures.ramp).endTick})"
    val held = node.arguments.firstOrNull { it.key == "enable" }
    val condition = if (held == null) running else "(${held.value})*$running"
    val arguments = node.arguments.filter { it.key != "enable" } + FilterArgument("enable", condition)
    return FilterNode(node.name, arguments, node.fork)
  }

  private fun taps(
    scale: Double,
    sigma: String,
    count: Int,
    step: Double,
    plane: String = "lum",
  ): String {
    val reads = mutableListOf("$plane(X,Y)")
    for (index in 1..count) {
      val offset = "${index * step * width * scale}*$sigma"
      val weight = TapePictureSignal.tapWeight(index, step)
      reads += "$weight*($plane(X+$offset,Y)+$plane(X-$offset,Y))"
    }
    return "(${reads.joinToString("+")})/${TapePictureSignal.tapSum(count, step)}"
  }

  private fun FilterNode.switchedOn(condition: String): FilterNode =
    FilterNode(name, arguments + FilterArgument("enable", condition), fork)

  private companion object {
    const val CHROMA_SCALE = 0.5
    val DRAWING = setOf("geq", "gblur", "lut2", "blend")
  }
}

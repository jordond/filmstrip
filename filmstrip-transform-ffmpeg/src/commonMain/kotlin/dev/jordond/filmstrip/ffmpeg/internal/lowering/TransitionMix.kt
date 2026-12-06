package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effects.hdrLightMix
import dev.jordond.filmstrip.effects.overlay.FrameRun
import dev.jordond.filmstrip.effects.overlay.FrameRuns
import dev.jordond.filmstrip.effects.overlay.mergeFrameClock
import dev.jordond.filmstrip.effects.overlay.mergePlaneClock
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import java.util.Locale

internal enum class MixSide {
  Earlier,
  Later,
}

internal class LightMix(
  val transfer: HdrTransfer,
  val format: FilterNode,
  val sidecars: MutableList<Sidecar>,
)

internal fun transitionMixNode(
  transition: ResolvedTransition,
  rate: FrameRate,
  side: MixSide,
): FilterNode = blendNode(listOf(transition), rate, side, shortest = true, CodeMix)

internal fun dissolveNode(
  transitions: List<ResolvedTransition>,
  rate: FrameRate,
): FilterNode = blendNode(transitions, rate, MixSide.Earlier, shortest = false, CodeMix)

internal fun lightMixNode(
  transitions: List<ResolvedTransition>,
  rate: FrameRate,
  side: MixSide,
  shortest: Boolean,
): FilterNode = blendNode(transitions, rate, side, shortest, LightBlend)

internal fun FilterGraphBuilder.mixColourEdge(
  read: String,
  colour: String,
  label: String,
  edge: ResolvedTransition,
  rate: FrameRate,
  side: MixSide,
  light: LightMix?,
) {
  if (light == null) {
    chain(listOf(read, colour), listOf(transitionMixNode(edge, rate, side)), label)
    return
  }
  val partner = edge.partner
  check(partner is TransitionPartner.Colour) { "A colour edge mixes with a colour partner only." }
  val painted = "${label}paint"
  chain(listOf(colour), hdrPaintNodes(partner.color, light.transfer), painted)
  mixInLight(read, painted, label, listOf(edge), rate, side, shortest = true, light)
}

internal fun lightMixFilterNames(transfer: HdrTransfer): Set<String> {
  val mix = hdrLightMix(transfer)
  return FilterFragment(chain = mix.toLight + mix.encode + mix.toGrade).filterNames()
}

internal fun FilterGraphBuilder.mixInLight(
  main: String,
  other: String,
  label: String,
  transitions: List<ResolvedTransition>,
  rate: FrameRate,
  side: MixSide,
  shortest: Boolean,
  light: LightMix,
) {
  val mix = hdrLightMix(light.transfer)
  light.sidecars += mix.sidecars
  val kept = "${label}kept"
  val mixing = "${label}mixing"
  split(main, listOf(kept, mixing))
  val mainLight = "${label}light"
  val otherLight = "${label}otherlight"
  chain(listOf(mixing), mix.toLight, mainLight)
  chain(listOf(other), mix.toLight, otherLight)
  val window = windowOf(transitions, rate)
  val mixed = "${label}mixed"
  chain(
    listOf(mainLight, otherLight),
    listOf(
      lightMixNode(transitions, rate, side, shortest),
      mix.encode.enabledOver(window),
    ) + mix.toGrade + light.format,
    mixed,
  )
  chain(listOf(kept, mixed), listOf(FilterNode("blend", "all_expr" to "B", "enable" to window)), label)
}

private fun interface MixExpression {
  fun of(
    side: MixSide,
    weight: String,
  ): String
}

private val CodeMix =
  MixExpression { side, weight ->
    when (side) {
      MixSide.Earlier -> "floor(A+(B-A)*($weight)+0.5)"
      MixSide.Later -> "floor(B+(A-B)*($weight)+0.5)"
    }
  }

private val LightBlend =
  MixExpression { side, weight ->
    when (side) {
      MixSide.Earlier -> "A+(B-A)*($weight)"
      MixSide.Later -> "B+(A-B)*($weight)"
    }
  }

private fun blendNode(
  transitions: List<ResolvedTransition>,
  rate: FrameRate,
  side: MixSide,
  shortest: Boolean,
  mix: MixExpression,
): FilterNode {
  val weight = FrameRuns(transitions.flatMap { transitionWeights(it).runs }).on(mergePlaneClock(rate))
  val expression = mix.of(side, weight)
  val arguments =
    listOfNotNull(
      ("shortest" to "1").takeIf { shortest },
      "all_expr" to expression,
      "enable" to windowOf(transitions, rate),
    )
  return FilterNode("blend", *arguments.toTypedArray())
}

private fun windowOf(
  transitions: List<ResolvedTransition>,
  rate: FrameRate,
): String {
  val clock = mergeFrameClock(rate)
  return transitions.joinToString("+") { "between($clock,${it.slots.first},${it.slots.last})" }
}

private fun FilterNode.enabledOver(window: String): FilterNode =
  FilterNode(name, arguments + FilterArgument("enable", window), fork)

internal fun transitionWeights(transition: ResolvedTransition): FrameRuns {
  val runs = mutableListOf<FrameRun>()
  transition.slots.forEach { slot ->
    val written = weightText(transitionProgressAt(slot, transition.slots, transition.easing))
    if (runs.lastOrNull()?.value != written) runs += FrameRun(Math.toIntExact(slot), written)
  }
  return FrameRuns(runs)
}

internal fun weightText(weight: Double): String = String.format(Locale.ROOT, WEIGHT_FORMAT, weight)

internal const val WEIGHT_FORMAT = "%.17g"

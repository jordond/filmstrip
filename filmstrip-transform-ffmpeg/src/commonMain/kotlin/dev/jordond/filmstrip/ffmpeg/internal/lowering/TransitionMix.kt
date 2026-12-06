package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effects.overlay.FrameRun
import dev.jordond.filmstrip.effects.overlay.FrameRuns
import dev.jordond.filmstrip.effects.overlay.mergeFrameClock
import dev.jordond.filmstrip.effects.overlay.mergePlaneClock
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import java.util.Locale

internal enum class MixSide {
  Earlier,
  Later,
}

internal fun transitionMixNode(
  transition: ResolvedTransition,
  rate: FrameRate,
  side: MixSide,
): FilterNode {
  val weight = transitionWeights(transition).on(mergePlaneClock(rate))
  val expression =
    when (side) {
      MixSide.Earlier -> "floor(A+(B-A)*($weight)+0.5)"
      MixSide.Later -> "floor(B+(A-B)*($weight)+0.5)"
    }
  val window = "between(${mergeFrameClock(rate)},${transition.slots.first},${transition.slots.last})"
  return FilterNode("blend", "shortest" to "1", "all_expr" to expression, "enable" to window)
}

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

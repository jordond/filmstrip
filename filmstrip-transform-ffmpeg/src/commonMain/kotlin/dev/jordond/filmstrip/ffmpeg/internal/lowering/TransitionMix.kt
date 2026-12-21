package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effect.fullChromaFormat
import dev.jordond.filmstrip.effects.hdrLightMix
import dev.jordond.filmstrip.effects.overlay.FrameRun
import dev.jordond.filmstrip.effects.overlay.FrameRuns
import dev.jordond.filmstrip.effects.overlay.mergeFrameClock
import dev.jordond.filmstrip.effects.overlay.mergePlaneClock
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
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

internal enum class MixShape {
  Blend,
  Wipe,
  Move,
}

internal val TransitionKind.mixShape: MixShape
  get() =
    when (this) {
      TransitionKind.Dissolve,
      is TransitionKind.FadeThrough,
      -> MixShape.Blend
      is TransitionKind.Wipe -> MixShape.Wipe
      is TransitionKind.Slide,
      is TransitionKind.Push,
      -> MixShape.Move
      else -> error("No mix shape for transition kind $this.")
    }

internal fun transitionMixNode(
  transition: ResolvedTransition,
  rate: FrameRate,
  side: MixSide,
  frame: Size,
): FilterNode =
  when (transition.kind.mixShape) {
    MixShape.Blend -> blendNode(listOf(transition), rate, side, shortest = true, CodeMix)
    MixShape.Wipe -> wipeNode(listOf(transition), rate, side, frame, shortest = true)
    MixShape.Move -> error("A slide or a push moves its pictures through moveInFullChroma, not one node.")
  }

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
  frame: Size,
  pixelFormat: String,
  light: LightMix?,
) {
  val other =
    if (light == null) {
      colour
    } else {
      val partner = edge.partner
      check(partner is TransitionPartner.Colour) { "A colour edge mixes with a colour partner only." }
      "${label}paint".also { chain(listOf(colour), hdrPaintNodes(partner.color, light.transfer), it) }
    }
  val shape = edge.kind.mixShape
  when {
    shape == MixShape.Move -> {
      moveInFullChroma(read, other, label, listOf(edge), rate, side, frame, pixelFormat, shortest = true)
    }
    shape == MixShape.Blend && light != null -> {
      mixInLight(read, other, label, listOf(edge), rate, side, shortest = true, light)
    }
    else -> {
      chain(listOf(read, other), listOf(transitionMixNode(edge, rate, side, frame)), label)
    }
  }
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
  chain(listOf(kept, mixed), listOf(pickNode(transitions, rate)), label)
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
      MixSide.Earlier -> dissolvedCodeExpression("A", "B", weight)
      MixSide.Later -> dissolvedCodeExpression("B", "A", weight)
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

internal fun wipeNode(
  transitions: List<ResolvedTransition>,
  rate: FrameRate,
  side: MixSide,
  frame: Size,
  shortest: Boolean,
): FilterNode {
  val arguments =
    listOfNotNull(
      ("shortest" to "1").takeIf { shortest },
      "all_expr" to wipeExpression(transitions, rate, side, frame),
      "enable" to windowOf(transitions, rate),
    )
  return FilterNode("blend", *arguments.toTypedArray())
}

private class WipeGeometry(
  val position: String,
  val extent: Int,
  val revealsBelowEdge: Boolean,
)

private fun wipeGeometryOf(
  from: TransitionEdge,
  frame: Size,
): WipeGeometry =
  when (from) {
    TransitionEdge.Start -> WipeGeometry("X/SW", frame.width, revealsBelowEdge = true)
    TransitionEdge.Top -> WipeGeometry("Y/SH", frame.height, revealsBelowEdge = true)
    TransitionEdge.End -> WipeGeometry("X/SW", frame.width, revealsBelowEdge = false)
    TransitionEdge.Bottom -> WipeGeometry("Y/SH", frame.height, revealsBelowEdge = false)
  }

private fun wipeExpression(
  transitions: List<ResolvedTransition>,
  rate: FrameRate,
  side: MixSide,
  frame: Size,
): String {
  val later = if (side == MixSide.Earlier) "B" else "A"
  val earlier = if (side == MixSide.Earlier) "A" else "B"
  val planeClock = mergePlaneClock(rate)
  return transitions.foldRight(earlier) { transition, otherwise ->
    val kind = transition.kind
    check(kind is TransitionKind.Wipe) { "A wipe node lowers wipes only." }
    val geometry = wipeGeometryOf(kind.from, frame)
    val threshold = FrameRuns(wipeThresholds(transition, geometry)).on(planeClock)
    val below = if (geometry.revealsBelowEdge) later else earlier
    val above = if (geometry.revealsBelowEdge) earlier else later
    "if(between($planeClock,${transition.slots.first},${transition.slots.last})," +
      "if(lt(${geometry.position},($threshold)),$below,$above),$otherwise)"
  }
}

private fun wipeThresholds(
  transition: ResolvedTransition,
  geometry: WipeGeometry,
): List<FrameRun> {
  val runs = mutableListOf<FrameRun>()
  transition.slots.forEach { slot ->
    val edge = wipeEdgePx(transitionProgressAt(slot, transition.slots, transition.easing), geometry.extent)
    val written = (if (geometry.revealsBelowEdge) edge else geometry.extent - edge).toString()
    if (runs.lastOrNull()?.value != written) runs += FrameRun(Math.toIntExact(slot), written)
  }
  return runs
}

internal enum class MovedSide {
  Earlier,
  Later,
}

internal fun FilterGraphBuilder.moveInFullChroma(
  main: String,
  other: String,
  label: String,
  transitions: List<ResolvedTransition>,
  rate: FrameRate,
  side: MixSide,
  frame: Size,
  pixelFormat: String,
  shortest: Boolean,
) {
  val still = "${label}still"
  val moving = "${label}moving"
  split(main, listOf(still, moving))
  val (earlierRead, laterRead) = if (side == MixSide.Earlier) moving to other else other to moving
  val earlier = "${label}earlier".also { chain(listOf(earlierRead), fullChromaLift(pixelFormat), it) }
  val later = "${label}later".also { chain(listOf(laterRead), fullChromaLift(pixelFormat), it) }
  val under =
    if (transitions.none { it.kind is TransitionKind.Push }) {
      earlier
    } else {
      val base = "${label}under"
      val over = "${label}over"
      split(earlier, listOf(base, over))
      "${label}pushed".also {
        val pushed = moveOverlayNode(transitions, rate, frame, MovedSide.Earlier, pixelFormat, shortest = false)
        chain(listOf(base, over), listOf(pushed), it)
      }
    }
  val moved =
    "${label}moved".also {
      chain(
        listOf(under, later),
        listOf(moveOverlayNode(transitions, rate, frame, MovedSide.Later, pixelFormat, shortest)) +
          fullChromaReturn(pixelFormat),
        it,
      )
    }
  chain(listOf(still, moved), listOf(pickNode(transitions, rate)), label)
}

internal fun pickNode(
  transitions: List<ResolvedTransition>,
  rate: FrameRate,
): FilterNode = FilterNode("blend", "all_expr" to "B", "enable" to windowOf(transitions, rate))

internal fun fullChromaLift(pixelFormat: String): List<FilterNode> =
  listOf(NEIGHBOUR_SCALE, FilterNode("format", "pix_fmts" to fullChromaFormat(pixelFormat)))

internal fun fullChromaReturn(pixelFormat: String): List<FilterNode> =
  listOf(NEIGHBOUR_SCALE, FilterNode("format", "pix_fmts" to pixelFormat))

internal fun moveOverlayNode(
  transitions: List<ResolvedTransition>,
  rate: FrameRate,
  frame: Size,
  moved: MovedSide,
  pixelFormat: String,
  shortest: Boolean,
): FilterNode {
  val xs = mutableListOf<FrameRun>()
  val ys = mutableListOf<FrameRun>()
  transitions.forEach { transition ->
    transition.slots.forEach { slot ->
      val progress = transitionProgressAt(slot, transition.slots, transition.easing)
      val shift = shiftOf(transition.kind, frame, progress, moved)
      val from = Math.toIntExact(slot)
      if (xs.lastOrNull()?.value != shift.x.toString()) xs += FrameRun(from, shift.x.toString())
      if (ys.lastOrNull()?.value != shift.y.toString()) ys += FrameRun(from, shift.y.toString())
    }
  }
  val clock = mergeFrameClock(rate)
  val arguments =
    listOfNotNull(
      ("shortest" to "1").takeIf { shortest },
      "x" to FrameRuns(xs).on(clock),
      "y" to FrameRuns(ys).on(clock),
      "eval" to "frame",
      "format" to overlayFormatOf(pixelFormat),
      "enable" to windowOf(transitions, rate),
    )
  return FilterNode("overlay", *arguments.toTypedArray())
}

private class Shift(
  val x: Int,
  val y: Int,
)

private fun shiftOf(
  kind: TransitionKind,
  frame: Size,
  progress: Double,
  moved: MovedSide,
): Shift {
  val (from, pushes) =
    when (kind) {
      is TransitionKind.Slide -> kind.from to false
      is TransitionKind.Push -> kind.from to true
      else -> error("Only a slide or a push moves a picture.")
    }
  val horizontal = from == TransitionEdge.Start || from == TransitionEdge.End
  val extent = if (horizontal) frame.width else frame.height
  val offset = slideOffsetPx(progress, extent)
  val leading = from == TransitionEdge.Start || from == TransitionEdge.Top
  val along =
    when {
      moved == MovedSide.Later -> if (leading) offset - extent else extent - offset
      !pushes -> 0
      else -> if (leading) offset else -offset
    }
  return if (horizontal) Shift(along, 0) else Shift(0, along)
}

internal fun overlayFormatOf(pixelFormat: String): String =
  when (fullChromaFormat(pixelFormat)) {
    "yuv444p" -> "yuv444"
    "yuv444p10le" -> "yuv444p10"
    else -> error("No overlay format is known for $pixelFormat.")
  }

private val NEIGHBOUR_SCALE = FilterNode("scale", "flags" to "neighbor")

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

internal fun dissolvedCodeExpression(
  from: String,
  to: String,
  weight: String,
): String = "floor($from+($to-$from)*($weight)+0.5)"

internal fun weightText(weight: Double): String = String.format(Locale.ROOT, WEIGHT_FORMAT, weight)

internal const val WEIGHT_FORMAT = "%.17g"

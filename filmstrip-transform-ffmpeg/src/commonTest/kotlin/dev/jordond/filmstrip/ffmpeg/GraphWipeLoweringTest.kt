package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effects.overlay.FrameRun
import dev.jordond.filmstrip.effects.overlay.FrameRuns
import dev.jordond.filmstrip.effects.overlay.mergePlaneClock
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MixSide
import dev.jordond.filmstrip.ffmpeg.internal.lowering.dissolveNode
import dev.jordond.filmstrip.ffmpeg.internal.lowering.lightMixNode
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.ffmpeg.internal.lowering.transitionMixNode
import dev.jordond.filmstrip.ffmpeg.internal.lowering.wipeNode
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import io.kotest.assertions.withClue
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class GraphWipeLoweringTest : TransitionLoweringCase() {
  private fun wipedInto(vararg kinds: TransitionKind) =
    dissolveTrack(List(kinds.size + 1) { 1.seconds }, kinds = kinds.toList())

  private fun expression(
    transition: ResolvedTransition,
    side: MixSide,
  ): String =
    transitionMixNode(transition, rate, side, frame)
      .arguments
      .single { it.key == "all_expr" }
      .value

  private fun thresholds(
    transition: ResolvedTransition,
    extent: Int,
    fromStart: Boolean,
  ): String {
    val runs = mutableListOf<FrameRun>()
    transition.slots.forEach { slot ->
      val edge = wipeEdgePx(transitionProgressAt(slot, transition.slots, transition.easing), extent)
      val written = (if (fromStart) edge else extent - edge).toString()
      if (runs.lastOrNull()?.value != written) runs += FrameRun(slot.toInt(), written)
    }
    return FrameRuns(runs).on(mergePlaneClock(rate))
  }

  @Test
  fun `a wipe from the start bakes the shared edge per slot on the horizontal axis`() {
    val into = wipedInto(TransitionKind.Wipe(TransitionEdge.Start)).clips[1].transitionIn!!

    val text = expression(into, MixSide.Earlier)

    text shouldContain "lt(X/SW,(${thresholds(into, frame.width, fromStart = true)})),B,A)"
    text shouldNotContain "floor("
  }

  @Test
  fun `a wipe from the end counts the edge from the far side`() {
    val into = wipedInto(TransitionKind.Wipe(TransitionEdge.End)).clips[1].transitionIn!!

    expression(into, MixSide.Earlier) shouldContain
      "lt(X/SW,(${thresholds(into, frame.width, fromStart = false)})),A,B)"
  }

  @Test
  fun `a vertical wipe reads the row against the frame height`() {
    listOf(TransitionEdge.Top, TransitionEdge.Bottom).forEach { edge ->
      val into = wipedInto(TransitionKind.Wipe(edge)).clips[1].transitionIn!!

      withClue("$edge") {
        expression(into, MixSide.Earlier) shouldContain
          "lt(Y/SH,(${thresholds(into, frame.height, fromStart = edge == TransitionEdge.Top)}))"
      }
    }
  }

  @Test
  fun `the revealed side follows which lane holds the later picture`() {
    val into = wipedInto(TransitionKind.Wipe(TransitionEdge.Start)).clips[1].transitionIn!!

    expression(into, MixSide.Earlier) shouldContain "),B,A)"
    expression(into, MixSide.Later) shouldContain "),A,B)"
  }

  @Test
  fun `a clip wipe is one blend of the two lanes with the shared node and no shortest`() {
    val track = wipedInto(TransitionKind.Wipe(TransitionEdge.Top))
    val into = track.clips[1].transitionIn!!

    val graph = invocationOf(gridCompositionFor(track)).filterGraph

    graph shouldContain
      "[vdismain][vdisside]" + wipeNode(listOf(into), rate, MixSide.Earlier, frame, shortest = false).render() +
      "[vdissolve]"
    graph shouldNotContain "shortest"
  }

  @Test
  fun `a colour edge wipe is one blend of the frame then the colour with the shared node`() {
    val track = fadeThroughTrack(kind = TransitionKind.Wipe(TransitionEdge.End))
    val invocation = invocationOf(gridCompositionFor(track))
    val first = invocation.inputs.indexOfFirst { it.source.isColour() }
    val out = track.clips[0].transitionOut!!
    val into = track.clips[1].transitionIn!!

    val graph = invocation.filterGraph

    graph shouldContain "[$first:v]" + transitionMixNode(out, rate, MixSide.Earlier, frame).render() + "[vmix$first]"
    graph shouldContain "[${first + 1}:v]" + transitionMixNode(into, rate, MixSide.Later, frame).render()
  }

  @Test
  fun `a wipe beside a dissolve gives the dissolve its own blend and the wipe the next`() {
    val track = wipedInto(TransitionKind.Dissolve, TransitionKind.Wipe(TransitionEdge.Start))
    val dissolve = track.clips[1].transitionIn!!
    val wipe = track.clips[2].transitionIn!!

    val graph = invocationOf(gridCompositionFor(track)).filterGraph

    graph shouldContain "[vdisside]split=2[vdissidemix][vdissidewipe]"
    graph shouldContain "[vdismain][vdissidemix]" + dissolveNode(listOf(dissolve), rate).render() + "[vdismixed]"
    graph shouldContain
      "[vdismixed][vdissidewipe]" + wipeNode(listOf(wipe), rate, MixSide.Earlier, frame, shortest = false).render() +
      "[vdissolve]"
  }

  @Test
  fun `a kept HDR wipe picks codes with no light conversion on either partner`() =
    HdrTransfer.entries.forEach { transfer ->
      val clips = wipedInto(TransitionKind.Wipe(TransitionEdge.Start))
      val colours = fadeThroughTrack(kind = TransitionKind.Wipe(TransitionEdge.Start))
      val into = clips.clips[1].transitionIn!!
      val colourIn = colours.clips[1].transitionIn!!

      val clipGraph = hdrInvocationOf(gridCompositionFor(clips).keptOn(transfer)).filterGraph
      val colourGraph = hdrInvocationOf(gridCompositionFor(colours).keptOn(transfer)).filterGraph

      withClue("$transfer") {
        clipGraph shouldContain
          "[vdismain][vdisside]" + wipeNode(listOf(into), rate, MixSide.Earlier, frame, shortest = false).render()
        clipGraph shouldNotContain "kept]"
        clipGraph shouldNotContain lightMixNode(listOf(into), rate, MixSide.Earlier, shortest = false).render()
        colourGraph shouldContain transitionMixNode(colourIn, rate, MixSide.Later, frame).render()
        colourGraph shouldNotContain "kept]"
      }
    }
}

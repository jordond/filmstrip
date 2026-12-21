package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effects.overlay.FrameRun
import dev.jordond.filmstrip.effects.overlay.FrameRuns
import dev.jordond.filmstrip.effects.overlay.mergeFrameClock
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MixSide
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MovedSide
import dev.jordond.filmstrip.ffmpeg.internal.lowering.dissolveNode
import dev.jordond.filmstrip.ffmpeg.internal.lowering.fullChromaLift
import dev.jordond.filmstrip.ffmpeg.internal.lowering.fullChromaReturn
import dev.jordond.filmstrip.ffmpeg.internal.lowering.lightMixNode
import dev.jordond.filmstrip.ffmpeg.internal.lowering.moveOverlayNode
import dev.jordond.filmstrip.ffmpeg.internal.lowering.pickNode
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.ffmpeg.internal.lowering.wipeNode
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class GraphSlideLoweringTest : TransitionLoweringCase() {
  private fun movedInto(vararg kinds: TransitionKind) =
    dissolveTrack(List(kinds.size + 1) { 1.seconds }, kinds = kinds.toList())

  private fun argument(
    transition: ResolvedTransition,
    moved: MovedSide,
    key: String,
  ): String =
    moveOverlayNode(listOf(transition), rate, frame, moved, SDR_FORMAT, shortest = false)
      .arguments
      .single { it.key == key }
      .value

  private fun runsOf(
    transition: ResolvedTransition,
    extent: Int,
    place: (Int) -> Int,
  ): String {
    val runs = mutableListOf<FrameRun>()
    transition.slots.forEach { slot ->
      val offset = slideOffsetPx(transitionProgressAt(slot, transition.slots, transition.easing), extent)
      val written = place(offset).toString()
      if (runs.lastOrNull()?.value != written) runs += FrameRun(slot.toInt(), written)
    }
    return FrameRuns(runs).on(mergeFrameClock(rate))
  }

  @Test
  fun `a slide from the start places the later side per slot from the shared offset`() {
    val into = movedInto(TransitionKind.Slide(TransitionEdge.Start)).clips[1].transitionIn!!

    argument(into, MovedSide.Later, "x") shouldBe runsOf(into, frame.width) { it - frame.width }
    argument(into, MovedSide.Later, "y") shouldBe "0"
    argument(into, MovedSide.Later, "eval") shouldBe "frame"
    argument(into, MovedSide.Earlier, "x") shouldBe "0"
  }

  @Test
  fun `a slide from the end places the later side from the far side`() {
    val into = movedInto(TransitionKind.Slide(TransitionEdge.End)).clips[1].transitionIn!!

    argument(into, MovedSide.Later, "x") shouldBe runsOf(into, frame.width) { frame.width - it }
  }

  @Test
  fun `a vertical slide moves the later side down the rows`() {
    val top = movedInto(TransitionKind.Slide(TransitionEdge.Top)).clips[1].transitionIn!!
    val bottom = movedInto(TransitionKind.Slide(TransitionEdge.Bottom)).clips[1].transitionIn!!

    argument(top, MovedSide.Later, "y") shouldBe runsOf(top, frame.height) { it - frame.height }
    argument(top, MovedSide.Later, "x") shouldBe "0"
    argument(bottom, MovedSide.Later, "y") shouldBe runsOf(bottom, frame.height) { frame.height - it }
  }

  @Test
  fun `a push moves the earlier side out by the same offset`() {
    val start = movedInto(TransitionKind.Push(TransitionEdge.Start)).clips[1].transitionIn!!
    val bottom = movedInto(TransitionKind.Push(TransitionEdge.Bottom)).clips[1].transitionIn!!

    argument(start, MovedSide.Earlier, "x") shouldBe runsOf(start, frame.width) { it }
    argument(start, MovedSide.Later, "x") shouldBe runsOf(start, frame.width) { it - frame.width }
    argument(bottom, MovedSide.Earlier, "y") shouldBe runsOf(bottom, frame.height) { -it }
    argument(bottom, MovedSide.Later, "y") shouldBe runsOf(bottom, frame.height) { frame.height - it }
  }

  @Test
  fun `the overlay offsets at full chroma and only over the window`() {
    val into = movedInto(TransitionKind.Slide(TransitionEdge.Start)).clips[1].transitionIn!!

    argument(into, MovedSide.Later, "format") shouldBe "yuv444"
    val window = pickNode(listOf(into), rate).arguments.single { it.key == "enable" }.value
    argument(into, MovedSide.Later, "enable") shouldBe window
    fullChromaLift(SDR_FORMAT).render() shouldBe "scale=flags=neighbor,format=pix_fmts=yuv444p"
    fullChromaReturn(SDR_FORMAT).render() shouldBe "scale=flags=neighbor,format=pix_fmts=yuv420p"
    fullChromaLift(HDR_FORMAT).render() shouldBe "scale=flags=neighbor,format=pix_fmts=yuv444p10le"
    moveOverlayNode(listOf(into), rate, frame, MovedSide.Later, HDR_FORMAT, shortest = false)
      .arguments
      .single { it.key == "format" }
      .value shouldBe "yuv444p10"
  }

  @Test
  fun `a clip slide lifts both lanes and picks the moved frame over the window only`() {
    val track = movedInto(TransitionKind.Slide(TransitionEdge.Top))
    val into = track.clips[1].transitionIn!!

    val graph = invocationOf(gridCompositionFor(track)).filterGraph

    graph shouldContain "[vdismain]split=2[vdissolvestill][vdissolvemoving]"
    graph shouldContain "[vdissolvemoving]" + fullChromaLift(SDR_FORMAT).render() + "[vdissolveearlier]"
    graph shouldContain "[vdisside]" + fullChromaLift(SDR_FORMAT).render() + "[vdissolvelater]"
    val overlay = moveOverlayNode(listOf(into), rate, frame, MovedSide.Later, SDR_FORMAT, shortest = false)
    graph shouldContain
      "[vdissolveearlier][vdissolvelater]" + (listOf(overlay) + fullChromaReturn(SDR_FORMAT)).render() +
      "[vdissolvemoved]"
    graph shouldContain "[vdissolvestill][vdissolvemoved]" + pickNode(listOf(into), rate).render() + "[vdissolve]"
    graph shouldNotContain "[vdissolveover]"
  }

  @Test
  fun `a clip push lays the earlier side over itself before the later side arrives`() {
    val track = movedInto(TransitionKind.Push(TransitionEdge.End))
    val into = track.clips[1].transitionIn!!

    val graph = invocationOf(gridCompositionFor(track)).filterGraph

    graph shouldContain "[vdissolveearlier]split=2[vdissolveunder][vdissolveover]"
    val pushed = moveOverlayNode(listOf(into), rate, frame, MovedSide.Earlier, SDR_FORMAT, shortest = false)
    graph shouldContain "[vdissolveunder][vdissolveover]" + pushed.render() + "[vdissolvepushed]"
    graph shouldContain "[vdissolvepushed][vdissolvelater]"
  }

  @Test
  fun `a colour edge slide moves the clip and the colour by which side each is`() {
    val track = fadeThroughTrack(kind = TransitionKind.Slide(TransitionEdge.Start))
    val invocation = invocationOf(gridCompositionFor(track))
    val first = invocation.inputs.indexOfFirst { it.source.isColour() }
    val out = track.clips[0].transitionOut!!
    val into = track.clips[1].transitionIn!!

    val graph = invocation.filterGraph

    graph shouldContain "[vmixin]split=2[vmix${first}still][vmix${first}moving]"
    graph shouldContain "[vmix${first}moving]" + fullChromaLift(SDR_FORMAT).render() + "[vmix${first}earlier]"
    graph shouldContain "[$first:v]" + fullChromaLift(SDR_FORMAT).render() + "[vmix${first}later]"
    graph shouldContain
      "[vmix${first}earlier][vmix${first}later]" +
      moveOverlayNode(listOf(out), rate, frame, MovedSide.Later, SDR_FORMAT, shortest = true).render()
    graph shouldContain "[vmix${first}still][vmix${first}moved]" + pickNode(listOf(out), rate).render()
    val second = first + 1
    graph shouldContain "[$second:v]" + fullChromaLift(SDR_FORMAT).render() + "[vmix${second}earlier]"
    graph shouldContain "[vmix${second}moving]" + fullChromaLift(SDR_FORMAT).render() + "[vmix${second}later]"
    graph shouldContain "[vmix${second}still][vmix${second}moved]" + pickNode(listOf(into), rate).render()
  }

  @Test
  fun `a slide beside a dissolve and a wipe gives each its own stage`() {
    val track =
      movedInto(
        TransitionKind.Dissolve,
        TransitionKind.Wipe(TransitionEdge.Start),
        TransitionKind.Slide(TransitionEdge.Bottom),
      )
    val dissolve = track.clips[1].transitionIn!!
    val wipe = track.clips[2].transitionIn!!

    val graph = invocationOf(gridCompositionFor(track)).filterGraph

    graph shouldContain "[vdisside]split=3[vdissidemix][vdissidewipe][vdissidemove]"
    graph shouldContain "[vdismain][vdissidemix]" + dissolveNode(listOf(dissolve), rate).render() + "[vdismixed]"
    graph shouldContain
      "[vdismixed][vdissidewipe]" + wipeNode(listOf(wipe), rate, MixSide.Earlier, frame, shortest = false).render() +
      "[vdiswiped]"
    graph shouldContain "[vdiswiped]split=2[vdissolvestill][vdissolvemoving]"
    graph shouldContain "[vdissidemove]" + fullChromaLift(SDR_FORMAT).render() + "[vdissolvelater]"
  }

  @Test
  fun `a kept HDR slide and push move codes at ten bits with no light conversion`() =
    HdrTransfer.entries.forEach { transfer ->
      listOf(TransitionKind.Slide(TransitionEdge.Start), TransitionKind.Push(TransitionEdge.Top)).forEach { kind ->
        val clips = movedInto(kind)
        val colours = fadeThroughTrack(kind = kind)
        val into = clips.clips[1].transitionIn!!

        val clipGraph = hdrInvocationOf(gridCompositionFor(clips).keptOn(transfer)).filterGraph
        val colourGraph = hdrInvocationOf(gridCompositionFor(colours).keptOn(transfer)).filterGraph

        withClue("$transfer $kind") {
          clipGraph shouldContain "[vdisside]" + fullChromaLift(HDR_FORMAT).render() + "[vdissolvelater]"
          clipGraph shouldContain fullChromaReturn(HDR_FORMAT).render() + "[vdissolvemoved]"
          clipGraph shouldNotContain "kept]"
          clipGraph shouldNotContain lightMixNode(listOf(into), rate, MixSide.Earlier, shortest = false).render()
          colourGraph shouldContain fullChromaLift(HDR_FORMAT).render()
          colourGraph shouldNotContain "kept]"
        }
      }
    }

  private companion object {
    const val SDR_FORMAT = "yuv420p"
  }
}

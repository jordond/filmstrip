package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.effects.hdrLightMix
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MixSide
import dev.jordond.filmstrip.ffmpeg.internal.lowering.dissolveNode
import dev.jordond.filmstrip.ffmpeg.internal.lowering.hdrPaintNodes
import dev.jordond.filmstrip.ffmpeg.internal.lowering.lightMixNode
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.ffmpeg.internal.lowering.transitionMixNode
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import io.kotest.assertions.withClue
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class GraphHdrTransitionLoweringTest : TransitionLoweringCase() {
  @Test
  fun `a kept HDR colour edge paints its colour on the grade and mixes in light`() =
    HdrTransfer.entries.forEach { transfer ->
      val track = fadeThroughTrack()
      val invocation = hdrInvocationOf(gridCompositionFor(track).keptOn(transfer))
      val first = invocation.inputs.indexOfFirst { it.source.isColour() }
      val out = track.clips[0].transitionOut!!
      val into = track.clips[1].transitionIn!!

      val graph = invocation.filterGraph

      withClue("$transfer") {
        graph shouldContain "[$first:v]" + hdrPaintNodes(coral, transfer).render() + "[vmix${first}paint]"
        graph shouldContain "[vmixin]split=2[vmix${first}kept][vmix${first}mixing]"
        graph shouldContain lightMixNode(listOf(out), rate, MixSide.Earlier, shortest = true).render()
        graph shouldContain lightMixNode(listOf(into), rate, MixSide.Later, shortest = true).render()
        graph shouldContain hdrLightMix(transfer).encode.render()
        graph shouldContain "[vmix${first}kept][vmix${first}mixed]blend=all_expr=B:enable="
        graph shouldNotContain transitionMixNode(out, rate, MixSide.Earlier).render()
        graph shouldNotContain transitionMixNode(into, rate, MixSide.Later).render()
      }
    }

  @Test
  fun `a kept HDR dissolve mixes the two lanes in light with no shortest`() =
    HdrTransfer.entries.forEach { transfer ->
      val track = dissolveTrack(listOf(1.seconds, 1.seconds))
      val into = track.clips[1].transitionIn!!

      val graph = hdrInvocationOf(gridCompositionFor(track).keptOn(transfer)).filterGraph

      withClue("$transfer") {
        graph shouldContain "[vdismain]split=2[vdissolvekept][vdissolvemixing]"
        graph shouldContain "[vdisside]format=pix_fmts=yuv444p10le"
        graph shouldContain lightMixNode(listOf(into), rate, MixSide.Earlier, shortest = false).render()
        graph shouldContain "[vdissolvekept][vdissolvemixed]blend=all_expr=B:enable="
        graph shouldNotContain dissolveNode(listOf(into), rate).render()
      }
    }

  @Test
  fun `an SDR plan keeps its code mix and draws nothing in light`() {
    val faded = fadeThroughTrack()
    val dissolved = dissolveTrack(listOf(1.seconds, 1.seconds))
    val fadeGraph = invocationOf(gridCompositionFor(faded)).filterGraph
    val dissolveGraph = invocationOf(gridCompositionFor(dissolved)).filterGraph
    val colour = faded.clips[1].transitionIn!!.partner as TransitionPartner.Colour

    listOf(fadeGraph, dissolveGraph).forEach { graph ->
      graph shouldNotContain "kept]"
      graph shouldNotContain "mixing]"
      graph shouldNotContain "geq="
      graph shouldNotContain hdrPaintNodes(colour.color, HdrTransfer.Pq).render()
    }
    fadeGraph shouldContain "[vmixin]["
    dissolveGraph shouldContain
      "[vdismain][vdisside]" + dissolveNode(listOf(dissolved.clips[1].transitionIn!!), rate).render() + "[vdissolve]"
  }
}

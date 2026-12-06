package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effects.overlay.FrameRun
import dev.jordond.filmstrip.effects.overlay.FrameRuns
import dev.jordond.filmstrip.internal.periodText
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner

internal class DissolveLane(
  private val graph: FilterGraphBuilder,
  private val frameRate: FrameRate,
  private val format: FilterNode,
  private val light: LightMix?,
) {
  private class Head(
    val label: String,
    val frames: Long,
    val window: ResolvedTransition,
  )

  private val heads = mutableListOf<Head>()

  val isEmpty: Boolean get() = heads.isEmpty()

  fun splitHead(
    whole: String,
    index: Int,
    clip: ResolvedClip,
    slots: Long,
  ): String? {
    val window = clip.transitionIn?.takeIf { it.partner is TransitionPartner.Clip && !it.slots.isEmpty() }
    if (window == null) return whole

    val frames = minOf(window.slots.last - window.slots.first + 1, slots)
    if (frames >= slots) {
      heads += Head(whole, frames, window)
      return null
    }
    val head = "v${index}head"
    val body = "v${index}body"
    graph.split(whole, listOf("v${index}h", "v${index}b"))
    graph.chain(listOf("v${index}h"), listOf(FilterNode("trim", "end_frame" to "$frames"), RESTART_PTS), head)
    graph.chain(listOf("v${index}b"), listOf(FilterNode("trim", "start_frame" to "$frames"), RESTART_PTS), body)
    heads += Head(head, frames, window)
    return body
  }

  fun join(): String {
    var consumed = 0L
    val runs =
      heads.map { head ->
        FrameRun(Math.toIntExact(consumed), "N+${head.window.slots.first - consumed}").also { consumed += head.frames }
      }
    val joined = if (heads.size > 1) listOf(joinNode(), FilterNode("copy")) else emptyList()
    val stamp =
      listOf(
        FilterNode("settb", "expr" to frameRate.periodText),
        FilterNode("setpts", "expr" to FrameRuns(runs).on("N")),
      )
    return SIDE.also { graph.chain(heads.map { it.label }, joined + stamp, it) }
  }

  fun blend(
    main: String,
    side: String,
  ): String {
    graph.chain(listOf(main), listOf(format), PINNED_MAIN)
    graph.chain(listOf(side), listOf(format), PINNED_SIDE)
    val windows = heads.map { it.window }
    if (light != null) {
      graph.mixInLight(
        PINNED_MAIN,
        PINNED_SIDE,
        DISSOLVED,
        windows,
        frameRate,
        MixSide.Earlier,
        shortest = false,
        light,
      )
      return DISSOLVED
    }
    return DISSOLVED.also {
      graph.chain(listOf(PINNED_MAIN, PINNED_SIDE), listOf(dissolveNode(windows, frameRate)), it)
    }
  }

  private fun joinNode() = FilterNode("concat", "n" to heads.size.toString(), "v" to "1", "a" to "0")

  private companion object {
    const val SIDE = "vside"
    const val PINNED_MAIN = "vdismain"
    const val PINNED_SIDE = "vdisside"
    const val DISSOLVED = "vdissolve"
  }
}

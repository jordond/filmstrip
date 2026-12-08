package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effects.overlay.FrameRun
import dev.jordond.filmstrip.effects.overlay.FrameRuns
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.periodText
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner

internal class DissolveLane(
  private val graph: FilterGraphBuilder,
  private val frameRate: FrameRate,
  private val frame: Size,
  private val pixelFormat: String,
  private val light: LightMix?,
  private val windowSlot: Long = 0L,
) {
  private val format = FilterNode("format", "pix_fmts" to pixelFormat)

  private class Head(
    val label: String,
    val frames: Long,
    val window: ResolvedTransition,
    val opensAt: Long,
  )

  private val heads = mutableListOf<Head>()

  val isEmpty: Boolean get() = heads.isEmpty()

  fun splitHead(
    whole: String,
    index: Int,
    clip: ResolvedClip,
    slots: Long,
    skipped: Long = 0L,
  ): String? {
    val window = clip.transitionIn?.takeIf { it.partner is TransitionPartner.Clip && !it.slots.isEmpty() }
    if (window == null) return whole

    val remaining = window.slots.last - window.slots.first + 1 - skipped
    if (remaining <= 0) return whole

    val frames = minOf(remaining, slots)
    val opensAt = window.slots.first + skipped - windowSlot
    if (frames >= slots) {
      heads += Head(whole, frames, window, opensAt)
      return null
    }
    val head = "v${index}head"
    val body = "v${index}body"
    graph.split(whole, listOf("v${index}h", "v${index}b"))
    graph.chain(listOf("v${index}h"), listOf(FilterNode("trim", "end_frame" to "$frames"), RESTART_PTS), head)
    graph.chain(listOf("v${index}b"), listOf(FilterNode("trim", "start_frame" to "$frames"), RESTART_PTS), body)
    heads += Head(head, frames, window, opensAt)
    return body
  }

  fun join(): String {
    var consumed = 0L
    val runs =
      heads.map { head ->
        FrameRun(Math.toIntExact(consumed), "N+${head.opensAt - consumed}").also { consumed += head.frames }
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
    val stages =
      MixShape.entries.mapNotNull { shape ->
        windows.filter { it.kind.mixShape == shape }.takeIf { it.isNotEmpty() }?.let { shape to it }
      }
    val sides =
      if (stages.size == 1) {
        listOf(PINNED_SIDE)
      } else {
        stages.map { SIDE_COPY.getValue(it.first) }.also { graph.split(PINNED_SIDE, it) }
      }
    var current = PINNED_MAIN
    stages.forEachIndexed { index, (shape, shaped) ->
      val label = if (index == stages.size - 1) DISSOLVED else STAGED.getValue(shape)
      stage(shape, current, sides[index], shaped, label)
      current = label
    }
    return DISSOLVED
  }

  private fun stage(
    shape: MixShape,
    main: String,
    side: String,
    windows: List<ResolvedTransition>,
    label: String,
  ) {
    when {
      shape == MixShape.Move -> {
        graph.moveInFullChroma(main, side, label, windows, frameRate, MixSide.Earlier, frame, pixelFormat, false)
      }
      shape == MixShape.Wipe -> {
        graph.chain(listOf(main, side), listOf(wipeNode(windows, frameRate, MixSide.Earlier, frame, false)), label)
      }
      light != null -> {
        graph.mixInLight(main, side, label, windows, frameRate, MixSide.Earlier, shortest = false, light)
      }
      else -> {
        graph.chain(listOf(main, side), listOf(dissolveNode(windows, frameRate)), label)
      }
    }
  }

  private fun joinNode() = FilterNode("concat", "n" to heads.size.toString(), "v" to "1", "a" to "0")

  private companion object {
    const val SIDE = "vside"
    const val PINNED_MAIN = "vdismain"
    const val PINNED_SIDE = "vdisside"
    const val DISSOLVED = "vdissolve"
    val STAGED = mapOf(MixShape.Blend to "vdismixed", MixShape.Wipe to "vdiswiped", MixShape.Move to "vdismoved")
    val SIDE_COPY =
      mapOf(MixShape.Blend to "vdissidemix", MixShape.Wipe to "vdissidewipe", MixShape.Move to "vdissidemove")
  }
}

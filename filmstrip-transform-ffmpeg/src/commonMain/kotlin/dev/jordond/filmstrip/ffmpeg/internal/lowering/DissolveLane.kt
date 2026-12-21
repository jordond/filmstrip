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
  private val prefix: String = "v",
) {
  private val format = FilterNode("format", "pix_fmts" to pixelFormat)

  private class Head(
    val label: String,
    val frames: Long,
    val window: ResolvedTransition,
    val opensAt: Long,
  )

  private val clipTag = if (prefix == "v") "v" else "${prefix}v"
  private val labels = Labels(prefix)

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
    val head = "$clipTag${index}head"
    val body = "$clipTag${index}body"
    graph.split(whole, listOf("$clipTag${index}h", "$clipTag${index}b"))
    graph.chain(listOf("$clipTag${index}h"), listOf(FilterNode("trim", "end_frame" to "$frames"), RESTART_PTS), head)
    graph.chain(listOf("$clipTag${index}b"), listOf(FilterNode("trim", "start_frame" to "$frames"), RESTART_PTS), body)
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
    return labels.side.also { graph.chain(heads.map { it.label }, joined + stamp, it) }
  }

  fun blend(
    main: String,
    side: String,
  ): String {
    graph.chain(listOf(main), listOf(format), labels.pinnedMain)
    graph.chain(listOf(side), listOf(format), labels.pinnedSide)
    val windows = heads.map { it.window }
    val stages =
      MixShape.entries.mapNotNull { shape ->
        windows.filter { it.kind.mixShape == shape }.takeIf { it.isNotEmpty() }?.let { shape to it }
      }
    val sides =
      if (stages.size == 1) {
        listOf(labels.pinnedSide)
      } else {
        stages.map { labels.sideCopy.getValue(it.first) }.also { graph.split(labels.pinnedSide, it) }
      }
    var current = labels.pinnedMain
    stages.forEachIndexed { index, (shape, shaped) ->
      val label = if (index == stages.size - 1) labels.dissolved else labels.staged.getValue(shape)
      stage(shape, current, sides[index], shaped, label)
      current = label
    }
    return labels.dissolved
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

  private class Labels(
    prefix: String,
  ) {
    val side = "${prefix}side"
    val pinnedMain = "${prefix}dismain"
    val pinnedSide = "${prefix}disside"
    val dissolved = "${prefix}dissolve"
    val staged =
      mapOf(
        MixShape.Blend to "${prefix}dismixed",
        MixShape.Wipe to "${prefix}diswiped",
        MixShape.Move to "${prefix}dismoved",
      )
    val sideCopy =
      mapOf(
        MixShape.Blend to "${prefix}dissidemix",
        MixShape.Wipe to "${prefix}dissidewipe",
        MixShape.Move to "${prefix}dissidemove",
      )
  }
}

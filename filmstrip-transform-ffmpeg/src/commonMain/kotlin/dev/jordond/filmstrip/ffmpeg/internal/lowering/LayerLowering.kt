package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.fullChromaFormat
import dev.jordond.filmstrip.effects.overlay.mergeFrameClock
import dev.jordond.filmstrip.internal.periodText
import dev.jordond.filmstrip.internal.ratioText
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.transform.internal.negotiation.hasPicture
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedLayer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.effectsUnderFill
import dev.jordond.filmstrip.transform.internal.resolve.layerSlotsOf

internal class LayerLowering(
  private val graph: FilterGraphBuilder,
  negotiated: ResolvedComposition,
  private val pixelFormat: String,
  private val clipOf: (trackIndex: Int, clipIndex: Int, slots: Long) -> String,
  private val underFill: (read: String, lane: String) -> String,
) {
  private val frame = negotiated.output.size
  private val frameRate = negotiated.output.frameRate
  private val layerFormat = layerPixelFormat(pixelFormat)
  private val spreads = negotiated.effectsUnderFill.any { it.stage == EffectStage.Spatial }

  private class Laid(
    val trackIndex: Int,
    val track: ResolvedTrack,
    val layer: ResolvedLayer,
    val slots: List<LongRange>,
    val weight: Double,
  )

  private val laid: List<Laid> =
    negotiated.tracks.withIndex().drop(1).mapNotNull { (index, track) ->
      val layer = track.layer ?: return@mapNotNull null
      val slots = track.layerSlotsOf(frameRate)
      val weight = layerWeightOf(layer.opacity)
      if (slots.isEmpty() || weight <= 0.0) null else Laid(index, track, layer, slots, weight)
    }

  val isEmpty: Boolean get() = laid.isEmpty()

  fun mixOnto(base: String): String {
    var current = "vlayered".also { graph.chain(listOf(base), fullChromaLift(pixelFormat), it) }
    laid.forEach { current = mixed(current, it) }
    return "vlayers".also { graph.chain(listOf(current), fullChromaReturn(pixelFormat), it) }
  }

  private fun mixed(
    base: String,
    laid: Laid,
  ): String {
    val prefix = "l${laid.trackIndex}"
    val read = branchOf(laid, prefix)
    val window = laid.slots.joinToString("+") { "between(${mergeFrameClock(frameRate)},${it.first},${it.last})" }
    val label = "${prefix}mix"
    if (blends(laid)) {
      val opaque = "${prefix}opaque"
      graph.chain(listOf(read), listOf(format(fullChromaFormat(pixelFormat))), opaque)
      val rect = laid.layer.pixelRectIn(frame)
      val inside = "between(X,${rect.left},${rect.right - 1})*between(Y,${rect.top},${rect.bottom - 1})"
      val expression = "if($inside,${dissolvedCodeExpression("A", "B", weightText(laid.weight))},A)"
      val blend = FilterNode("blend", "all_expr" to expression, "enable" to window)
      graph.chain(listOf(base, opaque), listOf(blend), label)
      return label
    }
    val alpha = FilterNode("lutyuv", "a" to "round(val*${weightText(laid.weight)})")
    val faded = "${prefix}faded"
    graph.chain(listOf(read), listOf(format(layerFormat)) + listOfNotNull(alpha.takeIf { laid.weight < 1.0 }), faded)
    val over =
      FilterNode(
        "overlay",
        "x" to "0",
        "y" to "0",
        "eof_action" to "pass",
        "format" to overlayFormatOf(pixelFormat),
        "alpha" to OVERLAY_ALPHA,
        "enable" to window,
      )
    graph.chain(listOf(base, faded), listOf(over), label)
    return label
  }

  private fun branchOf(
    laid: Laid,
    prefix: String,
  ): String {
    val segments =
      laid.track.clips.mapIndexedNotNull { index, clip ->
        val slots = clip.pictureSlots(frameRate).takeIf { it > 0 } ?: return@mapIndexedNotNull null
        if (clip.source.hasPicture(clip.info)) clipOf(laid.trackIndex, index, slots) else clear(prefix, index, slots)
      }
    var current =
      segments.singleOrNull() ?: "${prefix}cat".also { label ->
        val concat = FilterNode("concat", "n" to segments.size.toString(), "v" to "1", "a" to "0")
        graph.chain(segments, listOf(concat, FilterNode("settb", "expr" to frameRate.periodText)), label)
      }
    val lead = outputSlotOf(laid.track.start, frameRate)
    if (lead > 0) {
      current =
        "${prefix}lead".also {
          graph.chain(
            listOf(current),
            listOf(FilterNode("tpad", "start" to lead.toString(), "color" to transparentColor())),
            it,
          )
        }
    }
    return underFill(current, prefix)
  }

  private fun clear(
    prefix: String,
    index: Int,
    slots: Long,
  ): String =
    "${prefix}v${index}clear".also {
      graph.source(
        listOf(
          FilterNode(
            "color",
            "c" to transparentColor(),
            "s" to "${frame.width}x${frame.height}",
            "r" to frameRate.ratioText,
          ),
          format(layerFormat),
          FilterNode("trim", "end_frame" to slots.toString()),
        ),
        it,
      )
    }

  private fun blends(laid: Laid): Boolean =
    !spreads &&
      laid.track.clips
        .filter { it.source.hasPicture(it.info) }
        .all { it.coversItsRect() }

  private fun ResolvedClip.coversItsRect(): Boolean =
    info.video?.hasAlpha != true && !placement.leavesBars && placement.canvases.isEmpty() &&
      effects.none { it.effect.fragment.crop != null }

  private fun format(pixelFormat: String): FilterNode = FilterNode("format", "pix_fmts" to pixelFormat)
}

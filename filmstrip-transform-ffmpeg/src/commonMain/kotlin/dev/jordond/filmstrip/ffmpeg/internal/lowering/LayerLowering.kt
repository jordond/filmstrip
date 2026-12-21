package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effect.fullChromaFormat
import dev.jordond.filmstrip.effects.overlay.mergeFrameClock
import dev.jordond.filmstrip.internal.periodText
import dev.jordond.filmstrip.internal.ratioText
import dev.jordond.filmstrip.media.HdrTransfer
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
  private val colourEdges: (read: String, trackIndex: Int) -> String = { read, _ -> read },
  private val sidecars: MutableList<Sidecar> = mutableListOf(),
) {
  private val transfer: HdrTransfer? = negotiated.hdrTransfer
  private val totalSlots: Long = outputSlotOf(negotiated.duration, negotiated.output.frameRate)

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
    val edges: LayerEdges,
  )

  private val laid: List<Laid> =
    negotiated.tracks.withIndex().drop(1).mapNotNull { (index, track) ->
      val layer = track.layer ?: return@mapNotNull null
      val slots = track.layerSlotsOf(frameRate)
      val weight = layerWeightOf(layer.opacity)
      val edges = LayerEdges(track.beneathEdges(frameRate), weight, frameRate, layer.pixelRectIn(frame))
      if (slots.isEmpty() || weight <= 0.0) null else Laid(index, track, layer, slots, weight, edges)
    }

  val isEmpty: Boolean get() = laid.isEmpty()

  fun mixOnto(base: String): String {
    transfer?.let { return lightMixOnto(base, it) }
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

      fun blendOf(
        weight: String,
        enable: String,
      ) = FilterNode(
        "blend",
        "all_expr" to "if($inside,${dissolvedCodeExpression("A", "B", weight)},A)",
        "enable" to enable,
      )
      if (laid.edges.isEmpty) {
        graph.chain(listOf(base, opaque), listOf(blendOf(weightText(laid.weight), window)), label)
        return label
      }
      val edgeWindow = laid.edges.window(mergeFrameClock(frameRate))
      val beside = "${prefix}beside"
      val edged = "${prefix}dissolved"
      graph.split(opaque, listOf(beside, edged))
      val steady = "${prefix}steady"
      graph.chain(listOf(base, beside), listOf(blendOf(weightText(laid.weight), "($window)*not($edgeWindow)")), steady)
      graph.chain(listOf(steady, edged), listOf(blendOf(laid.edges.weightExpression(), edgeWindow)), label)
      return label
    }
    val faded = fadedOf(laid, prefix, read)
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

  private fun fadedOf(
    laid: Laid,
    prefix: String,
    read: String,
  ): String {
    val faded = "${prefix}faded"
    if (laid.edges.isEmpty) {
      val alpha = FilterNode("lutyuv", "a" to "round(val*${weightText(laid.weight)})")
      graph.chain(listOf(read), listOf(format(layerFormat)) + listOfNotNull(alpha.takeIf { laid.weight < 1.0 }), faded)
    } else {
      val formatted = "${prefix}formatted"
      graph.chain(listOf(read), listOf(format(layerFormat)), formatted)
      val edged = laid.edges.lower(graph, formatted, prefix)
      graph.chain(listOf(edged), listOf(FilterNode("null")), faded)
    }
    return faded
  }

  private fun lightMixOnto(
    base: String,
    transfer: HdrTransfer,
  ): String {
    val faded = laid.associateWith { fadedOf(it, "l${it.trackIndex}", branchOf(it, "l${it.trackIndex}")) }
    val edges =
      (
        listOf(0L) +
          laid.flatMap { l ->
            l.slots.flatMap { listOf(it.first, it.last + 1) }
          }
      ).distinct().sorted()
    val spans =
      edges.zipWithNext().map { (from, until) -> from to until } +
        listOfNotNull((edges.last() to null).takeIf { edges.last() < totalSlots })
    val active =
      spans.map { (from, until) ->
        laid.filter { l -> until != null && l.slots.any { from >= it.first && until - 1 <= it.last } }
      }
    val baseCopies = fanned(base, spans.indices.map { "hlbase$it" })
    val layerCopies =
      faded.mapValues { (layer, label) ->
        val uses = active.indices.filter { layer in active[it] }
        uses.zip(fanned(label, uses.map { "${label}use$it" })).toMap()
      }
    val outputs =
      spans.mapIndexed { index, (from, until) ->
        val cut = cutOf(from, until)
        val head = "hlcut$index".also { graph.chain(listOf(baseCopies[index]), cut, it) }
        if (active[index].isEmpty()) return@mapIndexed head
        var current = head
        active[index].forEachIndexed { step, layer ->
          val over =
            "hlover${index}_$step".also {
              graph.chain(
                listOf(layerCopies.getValue(layer).getValue(index)),
                cut,
                it,
              )
            }
          val merged = "hlmix${index}_$step"
          graph.lightOver(current, over, merged, transfer, sidecars)
          current = merged
        }
        val returned = "hlback$index".also { graph.chain(listOf(current), fullChromaReturn(pixelFormat), it) }
        graph.restateGrade(returned, "hlgrade$index", transfer)
      }
    val concat = FilterNode("concat", "n" to outputs.size.toString(), "v" to "1", "a" to "0")
    return "vlayers".also {
      graph.chain(
        outputs,
        listOf(concat, FilterNode("settb", "expr" to frameRate.periodText), FilterNode("setpts", "expr" to "N")),
        it,
      )
    }
  }

  private fun fanned(
    label: String,
    copies: List<String>,
  ): List<String> {
    if (copies.size == 1) return listOf(label)
    graph.split(label, copies)
    return copies
  }

  private fun cutOf(
    from: Long,
    until: Long?,
  ): List<FilterNode> {
    val arguments =
      listOfNotNull(("start_frame" to from.toString()).takeIf { from > 0 }, until?.let { "end_frame" to it.toString() })
    return listOf(FilterNode("trim", *arguments.toTypedArray()), RESTART_PTS)
  }

  private fun branchOf(
    laid: Laid,
    prefix: String,
  ): String {
    val lead = outputSlotOf(laid.track.start, frameRate)
    val dissolve = DissolveLane(graph, frameRate, frame, pixelFormat, null, prefix = prefix)
    val segments =
      laid.track.clips.mapIndexedNotNull { index, clip ->
        val slots = clip.pictureSlots(frameRate).takeIf { it > 0 } ?: return@mapIndexedNotNull null
        if (clip.source.hasPicture(clip.info)) {
          dissolve.splitHead(clipOf(laid.trackIndex, index, slots), index, clip, slots)
        } else {
          clear(prefix, index, slots)
        }
      }
    var current =
      segments.singleOrNull() ?: "${prefix}cat".also { label ->
        val concat = FilterNode("concat", "n" to segments.size.toString(), "v" to "1", "a" to "0")
        graph.chain(segments, listOf(concat, FilterNode("settb", "expr" to frameRate.periodText)), label)
      }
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
    if (!dissolve.isEmpty) {
      val side = underFill(dissolve.join(), "${prefix}side")
      current = dissolve.blend(current, side)
    }
    current = colourEdges(current, laid.trackIndex)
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
    !spreads && laid.edges.onlyWeighs &&
      laid.track.clips
        .filter { it.source.hasPicture(it.info) }
        .all { it.coversItsRect() }

  private fun ResolvedClip.coversItsRect(): Boolean =
    info.video?.hasAlpha != true && !placement.leavesBars && placement.canvases.isEmpty() &&
      effects.none { it.effect.fragment.crop != null }

  private fun format(pixelFormat: String): FilterNode = FilterNode("format", "pix_fmts" to pixelFormat)
}

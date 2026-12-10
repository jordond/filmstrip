package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effects.overlay.FrameRun
import dev.jordond.filmstrip.effects.overlay.FrameRuns
import dev.jordond.filmstrip.effects.overlay.mergePlaneClock
import dev.jordond.filmstrip.internal.periodText
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.layerEdgeSpanOf
import dev.jordond.filmstrip.transform.internal.layerEdgeWeightOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.transitionProgressAt

internal class BeneathEdge(
  val transition: ResolvedTransition,
  val sense: LayerEdgeSense,
)

internal fun ResolvedTrack.beneathEdges(frameRate: FrameRate): List<BeneathEdge> =
  clips
    .filter { it.pictureSlots(frameRate) > 0 }
    .flatMap { clip ->
      listOfNotNull(
        clip.transitionIn?.let { BeneathEdge(it, LayerEdgeSense.In) },
        clip.transitionOut?.let { BeneathEdge(it, LayerEdgeSense.Out) },
      )
    }.filter { it.transition.partner is TransitionPartner.Beneath && !it.transition.slots.isEmpty() }

internal class LayerEdges(
  edges: List<BeneathEdge>,
  private val weight: Double,
  private val frameRate: FrameRate,
  private val rect: PixelRect,
) {
  private data class Geometry(
    val box: PixelRect,
    val shiftX: Int,
    val shiftY: Int,
  )

  private data class Step(
    val weight: Double,
    val geometry: Geometry?,
  )

  private class Piece(
    val from: Long,
    val until: Long?,
    val run: List<Step>?,
  )

  private val steps: Map<Long, Step> =
    sortedMapOf<Long, Step>().also { map ->
      edges.forEach { edge ->
        val transition = edge.transition
        transition.slots.forEach { slot ->
          map[slot] = stepOf(edge, transitionProgressAt(slot, transition.slots, transition.easing))
        }
      }
    }

  val isEmpty: Boolean get() = steps.isEmpty()

  val onlyWeighs: Boolean get() = steps.values.all { it.geometry == null }

  fun weightExpression(): String {
    val runs = mutableListOf<FrameRun>()

    fun add(
      from: Long,
      weight: Double,
    ) {
      val written = weightText(weight)
      if (runs.lastOrNull()?.value != written) runs += FrameRun(Math.toIntExact(from), written)
    }
    add(0L, weight)
    var previous: Long? = null
    steps.forEach { (slot, step) ->
      if (previous != null && previous != slot - 1) add(previous + 1, weight)
      add(slot, step.weight)
      previous = slot
    }
    previous?.let { add(it + 1, weight) }
    return FrameRuns(runs).on(mergePlaneClock(frameRate))
  }

  fun window(clock: String): String = runs().joinToString("+") { "between($clock,${it.first()},${it.last()})" }

  fun lower(
    graph: FilterGraphBuilder,
    read: String,
    prefix: String,
  ): String {
    val pieces = pieces()
    val inputs = pieces.indices.map { "${prefix}edge${it}in" }
    graph.split(read, inputs)
    val outputs =
      pieces.mapIndexed { index, piece ->
        val trim =
          listOfNotNull(
            ("start_frame" to piece.from.toString()).takeIf { piece.from > 0 },
            piece.until?.let { "end_frame" to it.toString() },
          )
        val shaped = piece.run?.let { listOf(geqOf(it)) } ?: baseNodes()
        val nodes = listOf(FilterNode("trim", *trim.toTypedArray()), RESTART_PTS) + shaped
        "${prefix}edge$index".also { graph.chain(listOf(inputs[index]), nodes, it) }
      }
    val concat = FilterNode("concat", "n" to outputs.size.toString(), "v" to "1", "a" to "0")
    return "${prefix}edged".also {
      graph.chain(
        outputs,
        listOf(concat, FilterNode("settb", "expr" to frameRate.periodText), FilterNode("setpts", "expr" to "N")),
        it,
      )
    }
  }

  private fun runs(): List<List<Long>> {
    val runs = mutableListOf<MutableList<Long>>()
    steps.keys.forEach { slot ->
      if (runs.isNotEmpty() && runs.last().last() == slot - 1) runs.last() += slot else runs += mutableListOf(slot)
    }
    return runs
  }

  private fun pieces(): List<Piece> {
    val runs = runs()
    val pieces = mutableListOf<Piece>()
    var cursor = 0L
    runs.forEach { run ->
      if (cursor < run.first()) pieces += Piece(cursor, run.first(), null)
      pieces += Piece(run.first(), run.last() + 1, run.map { steps.getValue(it) })
      cursor = run.last() + 1
    }
    pieces += Piece(cursor, null, null)
    return pieces
  }

  private fun baseNodes(): List<FilterNode> =
    if (weight < 1.0) {
      listOf(FilterNode("lutyuv", "a" to "round(val*${weightText(weight)})"))
    } else {
      listOf(FilterNode("null"))
    }

  private fun geqOf(run: List<Step>): FilterNode {
    val weights = table(run.map { weightText(it.weight) })
    if (run.all { it.geometry == null }) {
      return FilterNode("geq", "lum" to "p(X,Y)", "cb" to "p(X,Y)", "cr" to "p(X,Y)", "a" to "round(p(X,Y)*$weights)")
    }
    val boxes = run.map { it.geometry?.box ?: rect }
    val shiftX = table(run.map { (it.geometry?.shiftX ?: 0).toString() })
    val shiftY = table(run.map { (it.geometry?.shiftY ?: 0).toString() })
    val left = table(boxes.map { it.left.toString() })
    val right = table(boxes.map { (it.right - 1).toString() })
    val top = table(boxes.map { it.top.toString() })
    val bottom = table(boxes.map { (it.bottom - 1).toString() })
    val sample = "p(X-($shiftX),Y-($shiftY))"
    val inside = "between(X,$left,$right)*between(Y,$top,$bottom)"
    return FilterNode("geq", "lum" to sample, "cb" to sample, "cr" to sample, "a" to "round($sample*$inside*$weights)")
  }

  private fun table(values: List<String>): String {
    val runs = mutableListOf<FrameRun>()
    values.forEachIndexed { index, value -> if (runs.lastOrNull()?.value != value) runs += FrameRun(index, value) }
    val runs0 = FrameRuns(runs)
    return if (runs0.held) runs0.on("N") else "(${runs0.on("N")})"
  }

  private fun stepOf(
    edge: BeneathEdge,
    progress: Double,
  ): Step {
    val kind = edge.transition.kind
    if (kind == TransitionKind.Dissolve) return Step(layerEdgeWeightOf(weight, kind, edge.sense, progress), null)
    val from =
      when (kind) {
        is TransitionKind.Wipe -> kind.from
        is TransitionKind.Slide -> kind.from
        is TransitionKind.Push -> kind.from
        else -> error("A layer edge does not lower $kind.")
      }
    val horizontal = from == TransitionEdge.Start || from == TransitionEdge.End
    val extent = if (horizontal) rect.width else rect.height
    val span = layerEdgeSpanOf(kind, from, edge.sense, progress, extent)
    return if (horizontal) {
      Step(
        weight,
        Geometry(PixelRect(rect.left + span.start, rect.top, rect.left + span.end, rect.bottom), span.shift, 0),
      )
    } else {
      Step(
        weight,
        Geometry(PixelRect(rect.left, rect.top + span.start, rect.right, rect.top + span.end), 0, span.shift),
      )
    }
  }
}

package dev.jordond.filmstrip.media3.internal.route

import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.LayerEdgeSpan
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.layerEdgeSpanOf
import dev.jordond.filmstrip.transform.internal.layerEdgeWeightOf
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.transform.internal.transitionProgressAt

internal data class LayerEdge(
  val slots: LongRange,
  val easing: Easing,
  val kind: TransitionKind,
  val sense: LayerEdgeSense,
)

internal data class LaneLayer(
  val sequence: Int,
  val slots: List<LongRange>,
  val scissor: PixelRect,
  val opacity: Float,
  val secondSequence: Int? = null,
  val secondSlots: List<LongRange> = emptyList(),
  val windows: List<LaneWindow> = emptyList(),
  val edges: List<LayerEdge> = emptyList(),
)

internal enum class LayerEdgeMode { Wipe, Slide }

internal data class LayerEdgeDraw(
  val mode: LayerEdgeMode,
  val vertical: Boolean,
  val span: LayerEdgeSpan,
)

internal data class LayerDraw(
  val sequence: Int,
  val scissor: PixelRect,
  val opacity: Float,
  val secondSequence: Int? = null,
  val lanes: LaneDraw? = null,
  val edge: LayerEdgeDraw? = null,
)

internal fun List<LaneLayer>.drawsAt(
  slot: Long,
  transfer: HdrTransfer? = null,
): List<LayerDraw> =
  filter { layer -> layer.opacity > 0f && layer.slots.any { slot in it } }.map { it.drawAt(slot, transfer) }

private fun LaneLayer.drawAt(
  slot: Long,
  transfer: HdrTransfer?,
): LayerDraw {
  val edge = edges.firstOrNull { slot in it.slots }
  val progress = edge?.let { transitionProgressAt(slot, it.slots, it.easing) }
  val weight =
    if (edge == null || progress == null) {
      opacity
    } else {
      layerEdgeWeightOf(opacity.toDouble(), edge.kind, edge.sense, progress).toFloat()
    }
  return LayerDraw(
    sequence = sequence,
    scissor = scissor,
    opacity = weight,
    secondSequence = secondSequence,
    lanes = secondSequence?.let { lanesAt(slot, transfer) },
    edge = if (edge == null || progress == null) null else edge.geometryIn(progress, scissor),
  )
}

private fun LaneLayer.lanesAt(
  slot: Long,
  transfer: HdrTransfer?,
): LaneDraw {
  val window = windows.firstOrNull { slot in it.overlap }
  if (window == null) {
    return LaneDraw(
      LaneDrawMode.Show,
      shownLane = if (secondSlots.any { slot in it }) SECOND_LANE else FIRST_LANE,
      keepsAlpha = true,
    )
  }
  return window.drawAt(slot, scissor.right - scissor.left, scissor.bottom - scissor.top, transfer, scissor, true)
}

private fun LayerEdge.geometryIn(
  progress: Double,
  scissor: PixelRect,
): LayerEdgeDraw? {
  val from =
    when (val arm = kind) {
      is TransitionKind.Wipe -> arm.from
      is TransitionKind.Slide -> arm.from
      is TransitionKind.Push -> arm.from
      else -> return null
    }
  val vertical = from == TransitionEdge.Top || from == TransitionEdge.Bottom
  val extent = if (vertical) scissor.bottom - scissor.top else scissor.right - scissor.left
  return LayerEdgeDraw(
    mode = if (kind is TransitionKind.Wipe) LayerEdgeMode.Wipe else LayerEdgeMode.Slide,
    vertical = vertical,
    span = layerEdgeSpanOf(kind, from, sense, progress, extent),
  )
}

internal const val CODE_DIFFERENCES = 2 * EIGHT_BIT_CODES - 1

private const val LARGEST_CODE = EIGHT_BIT_CODES - 1

private const val BYTE_SHIFT = 8

private const val BYTE_MASK = 0xFF

internal fun layerStep(
  difference: Int,
  alphaCode: Int,
  opacity: Float,
): Int = dissolvedCode(0, difference, layerWeightOf(opacity, alphaCode / LARGEST_CODE.toDouble()))

internal fun layerSteps(opacity: Float): ByteArray {
  val entries = ByteArray(CODE_DIFFERENCES * EIGHT_BIT_CODES * 2)
  for (alphaCode in 0 until EIGHT_BIT_CODES) {
    for (column in 0 until CODE_DIFFERENCES) {
      val stored = layerStep(column - LARGEST_CODE, alphaCode, opacity) + LARGEST_CODE
      val at = (alphaCode * CODE_DIFFERENCES + column) * 2
      entries[at] = (stored and BYTE_MASK).toByte()
      entries[at + 1] = (stored shr BYTE_SHIFT).toByte()
    }
  }
  return entries
}

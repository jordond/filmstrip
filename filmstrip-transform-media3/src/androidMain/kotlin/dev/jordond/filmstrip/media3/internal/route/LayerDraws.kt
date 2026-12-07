package dev.jordond.filmstrip.media3.internal.route

import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.layerWeightOf

internal data class LaneLayer(
  val sequence: Int,
  val slots: List<LongRange>,
  val scissor: PixelRect,
  val opacity: Float,
)

internal data class LayerDraw(
  val sequence: Int,
  val scissor: PixelRect,
  val opacity: Float,
)

internal fun List<LaneLayer>.drawsAt(slot: Long): List<LayerDraw> =
  filter { layer -> layer.opacity > 0f && layer.slots.any { slot in it } }
    .map { LayerDraw(it.sequence, it.scissor, it.opacity) }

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

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.effect.TURN_PROGRAM
import dev.jordond.filmstrip.effect.WebGlPass
import kotlin.math.max

internal class Levels(
  val vertex: TextureMatrix,
  val levels: List<ClipLevel>,
  val cornersTested: Boolean,
)

internal fun isOffAxisTurn(matrix: FloatArray): Boolean {
  for (corner in CORNERS) {
    val x = matrix[0] * corner[0] + matrix[3] * corner[1] + matrix[6]
    val y = matrix[1] * corner[0] + matrix[4] * corner[1] + matrix[7]
    if (max(max(-x, x - 1f), max(-y, y - 1f)) > OUTSIDE_TOLERANCE) return true
  }
  return false
}

internal fun isOffAxisTurn(pass: WebGlPass): Boolean {
  if (pass.programKey != TURN_PROGRAM || pass.textureMatrixAt != null) return false
  val matrix = pass.uniforms[TEX_MATRIX_UNIFORM] ?: return false
  return isOffAxisTurn(matrix)
}

internal fun levelsOf(
  chain: List<WebGlPass>,
  canvasCuts: List<CanvasCut>,
): Levels {
  val cuts =
    canvasCuts.map { Cut(it.index, CANVAS_ORDER, it) } +
      chain.indices.filter { it > 0 && isOffAxisTurn(chain[it]) }.map { Cut(it - 1, TURN_ORDER, null) }
  var below = -1
  val levels =
    cuts.sortedWith(compareBy({ it.index }, { it.order })).map { cut ->
      val segment = TextureMatrix.of(chain.subList(below + 1, cut.index + 1))
      below = cut.index
      val canvas = cut.canvas
      if (canvas == null) {
        ClipLevel(segment, ClipLevel.UNIT_BOX, ClipLevel.BLACK, isBars = false)
      } else {
        ClipLevel(segment.then(canvas.canvasToContent), canvas.box, canvas.bars, isBars = true)
      }
    }
  return Levels(
    vertex = TextureMatrix.of(chain.subList(below + 1, chain.size)),
    levels = levels,
    cornersTested = chain.isNotEmpty() && isOffAxisTurn(chain[0]),
  )
}

internal fun levelCountOf(
  chain: List<WebGlPass>,
  canvases: Int,
): Int = canvases + chain.indices.count { it > 0 && isOffAxisTurn(chain[it]) }

private class Cut(
  val index: Int,
  val order: Int,
  val canvas: CanvasCut?,
)

private const val CANVAS_ORDER = 0
private const val TURN_ORDER = 1
private const val OUTSIDE_TOLERANCE = 1e-4f
private val CORNERS = listOf(floatArrayOf(0f, 0f), floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), floatArrayOf(1f, 1f))

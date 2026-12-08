package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.exactCrop
import dev.jordond.filmstrip.effect.fullChromaFormat
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.geometry.CanvasPlacement
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.drawnRect

internal fun ResolvedClip.drawnIn(frame: Size): PixelRect = drawnRect.inWholePixelsOf(frame)

internal fun fitScale(
  width: Int,
  height: Int,
): FilterNode = FilterNode("scale", "w" to width.toString(), "h" to height.toString())

internal fun scaledInto(
  rect: PixelRect,
  frame: Size,
): List<FilterNode> =
  buildList {
    add(fitScale(rect.width, rect.height))
    val kept = rect.keptIn(frame)
    if (kept.width != rect.width || kept.height != rect.height) {
      add(exactCrop(kept.width, kept.height, (-rect.left).coerceAtLeast(0), (-rect.top).coerceAtLeast(0)))
    }
  }

private fun PixelRect.keptIn(frame: Size): Size =
  Size(minOf(right, frame.width) - maxOf(left, 0), minOf(bottom, frame.height) - maxOf(top, 0))

internal fun PixelRect.drawnAt(grid: ChromaGrid): Pair<Int, Int> =
  grid.snap(left.coerceAtLeast(0)) to grid.snap(top.coerceAtLeast(0))

internal enum class ChromaGrid {
  Subsampled,
  Full,
  ;

  fun snap(pixels: Int): Int = if (this == Subsampled) pixels - pixels % 2 else pixels

  fun snap(position: String): String =
    if (this == Full) {
      position
    } else {
      position.toIntOrNull()?.let { (it - it.mod(2)).toString() } ?: "2*floor(($position)/2)"
    }

  fun after(nodes: List<FilterNode>): ChromaGrid {
    val format =
      nodes
        .lastOrNull { it.name == "format" }
        ?.arguments
        ?.firstOrNull { it.key == "pix_fmts" }
        ?.value ?: return this
    return if (format.split('|').all(FULL_CHROMA::matches)) Full else Subsampled
  }
}

private val FULL_CHROMA = Regex("(yuva?444p|gbra?p|rgb|bgr|argb|abgr|gray).*")

internal fun placedNodes(
  rect: PixelRect,
  frame: Size,
  padColor: String,
  grid: ChromaGrid,
): List<FilterNode> =
  buildList {
    addAll(scaledInto(rect, frame))
    val (x, y) = rect.drawnAt(grid)
    val reachesEveryEdge = x == 0 && y == 0 && rect.keptIn(frame) == frame
    if (!reachesEveryEdge) {
      add(
        FilterNode(
          "pad",
          "w" to grid.snap(frame.width).toString(),
          "h" to grid.snap(frame.height).toString(),
          "x" to x.toString(),
          "y" to y.toString(),
          "color" to padColor,
        ),
      )
    }
  }

internal fun canvasNodes(
  canvas: CanvasPlacement,
  padColor: String,
  pixelFormat: String,
): List<FilterNode> {
  val rect = canvas.contentInCanvas.inWholePixelsOf(canvas.size)
  val (x, y) = rect.drawnAt(ChromaGrid.Full)
  val onSubsampledGrid = listOf(canvas.size.width, canvas.size.height, x, y).all { it % 2 == 0 }
  val grid = if (onSubsampledGrid) ChromaGrid.Subsampled else ChromaGrid.Full
  val format = if (onSubsampledGrid) pixelFormat else fullChromaFormat(pixelFormat)
  return listOf(FilterNode("format", "pix_fmts" to format)) + placedNodes(rect, canvas.size, padColor, grid)
}

internal fun clearCanvasNodes(
  canvas: CanvasPlacement,
  pixelFormat: String,
): List<FilterNode> =
  listOf(FilterNode("scale", "out_range" to "limited")) +
    canvasNodes(canvas, transparentColor(), alphaPixelFormat(pixelFormat))

internal fun layerTailNodes(
  drawn: PixelRect,
  layer: PixelRect,
  frame: Size,
  frameRate: FrameRate,
  pixelFormat: String,
  slots: Long,
): List<FilterNode> {
  val inLayer =
    PixelRect(drawn.left - layer.left, drawn.top - layer.top, drawn.right - layer.left, drawn.bottom - layer.top)
  val format = layerPixelFormat(pixelFormat)
  val pad =
    FilterNode(
      "pad",
      "w" to frame.width.toString(),
      "h" to frame.height.toString(),
      "x" to (layer.left + inLayer.left.coerceAtLeast(0)).toString(),
      "y" to (layer.top + inLayer.top.coerceAtLeast(0)).toString(),
      "color" to transparentColor(),
    )
  return listOf(FilterNode("format", "pix_fmts" to format)) + scaledInto(inLayer, Size(layer.width, layer.height)) +
    pad + trailingNodes(frameRate, format, slots)
}

internal fun layerPixelFormat(pixelFormat: String): String = fullChromaFormat(alphaPixelFormat(pixelFormat))

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size

internal class PixelRect(
  val x: Int,
  val y: Int,
  val width: Int,
  val height: Int,
)

internal class HdrOverlayLayout(
  val region: PixelRect,
  val canvas: Size,
  val left: Int,
  val top: Int,
  private val largest: Size,
) {
  fun windowX(drawnX: Int): Int = left - (drawnX - region.x).coerceIn(-largest.width, region.width)

  fun windowY(drawnY: Int): Int = top - (drawnY - region.y).coerceIn(-largest.height, region.height)
}

internal fun hdrOverlayLayout(
  drawn: List<PixelRect>,
  frame: Size,
): HdrOverlayLayout {
  fun span(
    starts: List<Int>,
    ends: List<Int>,
    extent: Int,
  ): Pair<Int, Int> {
    val start = starts.min().coerceIn(0, extent - 1) and EVEN
    val end = (ends.max().coerceIn(0, extent) + 1 and EVEN).coerceAtMost(extent)
    return start to (end - start).coerceAtLeast(1)
  }

  val (x, width) = span(drawn.map { it.x }, drawn.map { it.x + it.width }, frame.width)
  val (y, height) = span(drawn.map { it.y }, drawn.map { it.y + it.height }, frame.height)
  val largest = Size(drawn.maxOf { it.width }, drawn.maxOf { it.height })
  val offsetsX = drawn.map { (it.x - x).coerceIn(-largest.width, width) }
  val offsetsY = drawn.map { (it.y - y).coerceIn(-largest.height, height) }
  val left = offsetsX.max().coerceAtLeast(0)
  val top = offsetsY.max().coerceAtLeast(0)

  return HdrOverlayLayout(
    region = PixelRect(x, y, width, height),
    canvas =
      Size(
        maxOf(left + largest.width, left - offsetsX.min() + width),
        maxOf(top + largest.height, top - offsetsY.min() + height),
      ),
    left = left,
    top = top,
    largest = largest,
  )
}

private const val EVEN = 1.inv()

@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageBitmap
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.heif.ASSEMBLY_TEXEL_BYTES
import dev.jordond.filmstrip.picture.heif.assemblyFrameBudget
import kotlin.js.ExperimentalWasmJsInterop

internal class FrameExtent(
  val coded: Size,
  val display: Size,
  val visible: Size,
)

internal fun DecodedFrame.extent(): FrameExtent =
  FrameExtent(
    Size(codedWidth, codedHeight),
    Size(displayWidth, displayHeight),
    Size(visibleRect.width, visibleRect.height),
  )

internal fun ImageBitmap.extent(): FrameExtent = Size(width, height).let { FrameExtent(it, it, it) }

internal const val TILE_CONVERSION_TEXEL_BYTES: Long = 32L

internal fun fitsBudget(
  size: Size,
  budget: Long,
  texelBytes: Long = ASSEMBLY_TEXEL_BYTES,
): Boolean {
  if (size.width < 0 || size.height < 0) return false
  return size.width.toLong() * size.height <= budget / texelBytes
}

internal fun sumFitsBudget(
  sizes: List<Size>,
  budget: Long,
): Boolean {
  val room = budget / ASSEMBLY_TEXEL_BYTES
  var total = 0L
  for (size in sizes) {
    if (size.width < 0 || size.height < 0) return false
    total += size.width.toLong() * size.height
    if (total > room) return false
  }
  return true
}

internal fun decodedExtentRefusal(
  extent: FrameExtent,
  declared: Size?,
  budget: Long = PICTURE_PEAK_CEILING,
  texelBytes: Long = ASSEMBLY_TEXEL_BYTES,
): String? {
  val sizes = listOf(extent.coded, extent.display, extent.visible)
  val widest = sizes.firstOrNull { !fitsBudget(it, budget, texelBytes) }
  if (widest != null) {
    return "The browser decoded a ${widest.width} by ${widest.height} frame, which does not fit in the $budget bytes " +
      "left for it, so nothing could be drawn from the picture."
  }
  if (declared == null) return null
  val over = listOf(extent.display, extent.visible).firstOrNull { !it.fitsDeclared(declared) }
  if (over != null) {
    return "The browser decoded a ${over.width} by ${over.height} frame from a picture that declares " +
      "${declared.width} by ${declared.height}, so nothing could be drawn from it."
  }
  return null
}

internal fun declaredExtentRefusal(
  declared: Size?,
  budget: Long = PICTURE_PEAK_CEILING,
  texelBytes: Long = ASSEMBLY_TEXEL_BYTES,
): String? {
  if (declared == null || fitsBudget(declared, budget, texelBytes)) return null
  return "The picture declares ${declared.width} by ${declared.height}, which does not fit in the $budget bytes " +
    "left for it, so nothing could be drawn from it."
}

private fun Size.fitsDeclared(declared: Size): Boolean =
  (width <= declared.width && height <= declared.height) || (width <= declared.height && height <= declared.width)

internal class FrameRefused(
  val reason: String,
) : RuntimeException(reason)

internal fun DecodedFrame.requireWithin(
  declared: Size?,
  budget: Long = PICTURE_PEAK_CEILING,
  texelBytes: Long = ASSEMBLY_TEXEL_BYTES,
) {
  decodedExtentRefusal(extent(), declared, budget, texelBytes)?.let { throw FrameRefused(it) }
}

internal fun ImageBitmap.refusalWithin(declared: Size?): String? =
  decodedExtentRefusal(extent(), declared).also { if (it != null) close() }

internal fun gridTotalRefusal(
  tiles: List<Size>,
  canvas: Size,
): String? {
  if (!fitsBudget(canvas, PICTURE_PEAK_CEILING)) {
    return "The ${canvas.width} by ${canvas.height} HEIC is too large to put together here."
  }
  if (!sumFitsBudget(tiles, PICTURE_PEAK_CEILING)) {
    return "The ${tiles.size} images of the ${canvas.width} by ${canvas.height} HEIC are too large to put together " +
      "here."
  }
  return null
}

internal fun heicTileRefusal(
  tiles: List<Size>,
  canvas: Size,
): String? {
  val budget = assemblyFrameBudget(canvas)
  val widest = tiles.firstOrNull { !fitsBudget(it, budget, TILE_CONVERSION_TEXEL_BYTES) } ?: return null
  return "The ${canvas.width} by ${canvas.height} HEIC is too large to put together here. One of its images is " +
    "${widest.width} by ${widest.height} and converting it needs $TILE_CONVERSION_TEXEL_BYTES bytes a texel beside " +
    "the canvas, with $budget bytes left."
}

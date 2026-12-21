package dev.jordond.filmstrip.transform.internal.geometry

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size

/**
 * The rect a layer at [placement] covers, moved onto whole pixels of a frame of [naturalSize].
 *
 * Each edge lands on the pixel edge [inWholePixelsOf] rounds it to, so the layer's clips fit a whole number of pixels
 * and every backend scissors the same ones. A layer with no placement covers the whole frame.
 */
@InternalFilmstripApi
public fun layerRectOf(
  placement: LayerPlacement?,
  naturalSize: Size,
): NormalizedRect {
  if (placement == null) return NormalizedRect.Full
  val pixels = placement.rect.inWholePixelsOf(naturalSize)
  return NormalizedRect(
    left = pixels.left.toFloat() / naturalSize.width,
    top = pixels.top.toFloat() / naturalSize.height,
    right = pixels.right.toFloat() / naturalSize.width,
    bottom = pixels.bottom.toFloat() / naturalSize.height,
  )
}

/**
 * The placement of a layer clip whose source frame is [sourceSize], run through [stages] and fitted into [layerRect]
 * of a frame of [naturalSize].
 *
 * The clip fits the rect's whole-pixel size the way [placementOf] fits a primary clip to the frame, then its rects are
 * placed in [layerRect], so [ClipPlacement.drawnRect] and [ClipPlacement.canvasInFrame] are fractions of the output
 * frame. [ClipPlacement.leavesBars] means bars inside the rect, which a backend leaves transparent.
 */
@InternalFilmstripApi
public fun layerPlacementOf(
  sourceSize: Size,
  stages: List<List<EffectSpec>>,
  layerRect: NormalizedRect,
  naturalSize: Size,
): ClipPlacement {
  val inRect = placementOf(sourceSize, stages, layerSolidSizeOf(layerRect, naturalSize))
  return ClipPlacement(
    fit = inRect.fit,
    canvases = inRect.canvases,
    drawnSize = inRect.drawnSize,
    drawnRect = inRect.drawnRect.placedIn(layerRect),
    canvasInFrame = inRect.canvasInFrame.placedIn(layerRect),
    leavesBars = inRect.leavesBars,
  )
}

/**
 * The size a solid on a layer covering [layerRect] of a frame of [naturalSize] is laid at, the rect's whole pixels.
 *
 * A solid laid at this size fills its rect under the default fit.
 */
@InternalFilmstripApi
public fun layerSolidSizeOf(
  layerRect: NormalizedRect,
  naturalSize: Size,
): Size {
  val pixels = layerRect.inWholePixelsOf(naturalSize)
  return Size(pixels.width, pixels.height)
}

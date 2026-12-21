package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.PictureOrientation
import kotlin.math.roundToInt

internal class PlacedPicture(
  val effect: OverlayEffect,
  val picture: GraphPicture,
  val placement: OverlayPlacement,
  val opacity: Float = 1f,
  val limits: List<Degradation> = emptyList(),
  val flipbook: Flipbook? = null,
)

internal sealed interface GraphPicture {
  class Opened(
    val image: ImageSource,
    val orientation: PictureOrientation = PictureOrientation.Normal,
  ) : GraphPicture

  class Graded(
    val raster: HdrOverlayRaster,
    val transfer: HdrTransfer,
  ) : GraphPicture
}

internal fun drawnRect(
  drawn: OverlayPlacement,
  drawnOn: Size,
): PixelRect {
  val width = drawn.size.width
  val height = drawn.size.height
  val anchorX = (drawn.frameAnchor.x * drawnOn.width).roundToInt()
  val anchorY = (drawn.frameAnchor.y * drawnOn.height).roundToInt()

  return PixelRect(
    x = anchorX - (drawn.overlayAnchor.x * width).roundToInt(),
    y = anchorY - (drawn.overlayAnchor.y * height).roundToInt(),
    width = width,
    height = height,
  )
}

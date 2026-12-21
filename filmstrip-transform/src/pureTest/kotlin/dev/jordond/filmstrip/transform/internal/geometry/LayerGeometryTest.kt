package dev.jordond.filmstrip.transform.internal.geometry

import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedLayer
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.roundToInt
import kotlin.test.Test

class LayerGeometryTest {
  @Test
  fun aLayerRectSnapsToWholePixelsOfTheNaturalFrame() {
    val placement = LayerPlacement(NormalizedRect(0.3002f, 0.2997f, 0.7003f, 0.6996f))
    val rect = layerRectOf(placement, HD)

    rect.inWholePixelsOf(HD) shouldBe placement.rect.inWholePixelsOf(HD)
    rect.inWholePixelsOf(HD) shouldBe PixelRect(576, 324, 1345, 756)
    listOf(rect.left to HD.width, rect.right to HD.width, rect.top to HD.height, rect.bottom to HD.height)
      .forEach { (edge, extent) -> (edge * extent) shouldBe ((edge * extent).roundToInt().toFloat() plusOrMinus EPS) }
  }

  @Test
  fun noPlacementCoversTheWholeFrame() {
    layerRectOf(null, HD) shouldBe NormalizedRect.Full
  }

  @Test
  fun aFourByThreeClipInASixteenByNineRectLeavesBarsInsideTheRect() {
    val rect = layerRectOf(LayerPlacement(MIDDLE), HD)
    val placement = layerPlacementOf(FOUR_BY_THREE, listOf(emptyList()), rect, HD)
    val inRect = placementOf(FOUR_BY_THREE, listOf(emptyList()), Size(768, 432))

    placement.leavesBars shouldBe true
    placement.drawnRect shouldBe inRect.drawnRect.placedIn(rect)
    placement.canvasInFrame shouldBe inRect.canvasInFrame.placedIn(rect)
    placement.drawnRect.top shouldBe (rect.top plusOrMinus EPS)
    placement.drawnRect.bottom shouldBe (rect.bottom plusOrMinus EPS)
    (placement.drawnRect.left > rect.left + EPS) shouldBe true
    (placement.drawnRect.right < rect.right - EPS) shouldBe true
  }

  @Test
  fun aCropFitOvershootsTheRect() {
    val rect = layerRectOf(LayerPlacement(MIDDLE), HD)
    val placement = layerPlacementOf(FOUR_BY_THREE, listOf(listOf(Scale(1080, Fit.Crop))), rect, HD)

    placement.leavesBars shouldBe false
    placement.drawnRect.left shouldBe (rect.left plusOrMinus EPS)
    placement.drawnRect.right shouldBe (rect.right plusOrMinus EPS)
    (placement.drawnRect.top < rect.top - EPS) shouldBe true
    (placement.drawnRect.bottom > rect.bottom + EPS) shouldBe true
  }

  @Test
  fun aLayerSolidIsTheSnappedRectsSize() {
    val rect = layerRectOf(LayerPlacement(NormalizedRect(0.3002f, 0.2997f, 0.7003f, 0.6996f)), HD)

    layerSolidSizeOf(rect, HD) shouldBe Size(769, 432)
  }

  @Test
  fun aClipCoveringItsRectOnOneAxisLeavesNoRowOutsideTheScissorAtAnotherFrameSize() {
    val rect = layerRectOf(LayerPlacement(NormalizedRect(0.3002f, 0.2131f, 0.7003f, 0.6517f)), HD)
    val placement = layerPlacementOf(FOUR_BY_THREE, listOf(emptyList()), rect, HD)
    val drawn = placement.drawnRect.inWholePixelsOf(SMALL)
    val scissor = ResolvedLayer(rect, 1f).pixelRectIn(SMALL)

    drawn.top shouldBe scissor.top
    drawn.bottom shouldBe scissor.bottom
  }

  private companion object {
    const val EPS = 1e-4f
    val HD = Size(1920, 1080)
    val SMALL = Size(1280, 720)
    val FOUR_BY_THREE = Size(1440, 1080)
    val MIDDLE = NormalizedRect(0.3f, 0.3f, 0.7f, 0.7f)
  }
}

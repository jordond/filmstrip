package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.test.OverlayPixels
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class LayerBlendTest {
  @Test
  fun theWeightIsOpacityTimesStraightAlpha() {
    layerWeightOf(0.5f, 0.6) shouldBe (0.3 plusOrMinus 1e-9)
    layerWeightOf(0.5f) shouldBe 0.5
    layerWeightOf(0f, 0.6) shouldBe 0.0
  }

  @Test
  fun aLayerCodeIsTheSourceOverCodeAtHalfAThirdAndTwoThirds() {
    listOf(0.5f, 1f / 3f, 2f / 3f).forEach { opacity ->
      val weight = layerWeightOf(opacity)
      dissolvedCode(100, 200, weight) shouldBe OverlayPixels.sourceOver(100, 200, opacity)
      (0..255 step 5).forEach { under ->
        (0..255 step 7).forEach { over ->
          dissolvedCode(under, over, weight) shouldBe OverlayPixels.sourceOver(under, over, opacity)
        }
      }
    }
  }
}

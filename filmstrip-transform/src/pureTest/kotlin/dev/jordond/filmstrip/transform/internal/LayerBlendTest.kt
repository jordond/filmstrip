package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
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

  @Test
  fun aDissolveScalesTheLayerWeightAndEveryOtherKindKeepsIt() {
    val third = 1.0 / 3.0
    val dissolve = TransitionKind.Dissolve
    layerEdgeWeightOf(0.5, dissolve, LayerEdgeSense.In, third) shouldBe (0.5 * third plusOrMinus 1e-9)
    layerEdgeWeightOf(0.5, dissolve, LayerEdgeSense.In, 1 - third) shouldBe (0.5 * (1 - third) plusOrMinus 1e-9)
    layerEdgeWeightOf(0.5, dissolve, LayerEdgeSense.Out, third) shouldBe (0.5 * (1 - third) plusOrMinus 1e-9)
    layerEdgeWeightOf(0.5, dissolve, LayerEdgeSense.Out, 1 - third) shouldBe (0.5 * third plusOrMinus 1e-9)
    LayerEdgeSense.entries.forEach { sense ->
      layerEdgeWeightOf(0.5, TransitionKind.Wipe(TransitionEdge.Start), sense, third) shouldBe 0.5
      layerEdgeWeightOf(0.5, TransitionKind.Slide(TransitionEdge.Top), sense, third) shouldBe 0.5
      layerEdgeWeightOf(0.5, TransitionKind.Push(TransitionEdge.End), sense, third) shouldBe 0.5
    }
  }

  @Test
  fun aWipeSweepsFromItsEdgeOnAnInEdgeAndTheLayerKeepsTheFarSideOnAnOutEdge() {
    val third = 1.0 / 3.0
    listOf(TransitionEdge.Start, TransitionEdge.Top).forEach { from ->
      val wipe = TransitionKind.Wipe(from)
      layerEdgeSpanOf(wipe, from, LayerEdgeSense.In, third, 90) shouldBe LayerEdgeSpan(0, 30, 0)
      layerEdgeSpanOf(wipe, from, LayerEdgeSense.Out, third, 90) shouldBe LayerEdgeSpan(30, 60, 0)
    }
    listOf(TransitionEdge.End, TransitionEdge.Bottom).forEach { from ->
      val wipe = TransitionKind.Wipe(from)
      layerEdgeSpanOf(wipe, from, LayerEdgeSense.In, third, 90) shouldBe LayerEdgeSpan(60, 30, 0)
      layerEdgeSpanOf(wipe, from, LayerEdgeSense.Out, third, 90) shouldBe LayerEdgeSpan(0, 60, 0)
    }
  }

  @Test
  fun aSlideCarriesTheLayerInFromItsEdgeAndAwayFromItOnAnOutEdge() {
    val third = 1.0 / 3.0
    val slide = TransitionKind.Slide(TransitionEdge.Start)
    layerEdgeSpanOf(slide, TransitionEdge.Start, LayerEdgeSense.In, third, 90) shouldBe LayerEdgeSpan(0, 30, -60)
    layerEdgeSpanOf(slide, TransitionEdge.Start, LayerEdgeSense.Out, third, 90) shouldBe LayerEdgeSpan(30, 60, 30)
    layerEdgeSpanOf(slide, TransitionEdge.End, LayerEdgeSense.In, third, 90) shouldBe LayerEdgeSpan(60, 30, 60)
    layerEdgeSpanOf(slide, TransitionEdge.End, LayerEdgeSense.Out, third, 90) shouldBe LayerEdgeSpan(0, 60, -30)
    layerEdgeSpanOf(slide, TransitionEdge.Top, LayerEdgeSense.Out, third, 60) shouldBe LayerEdgeSpan(20, 40, 20)
  }

  @Test
  fun anOutEdgeFollowsTheTimeOrderOfTheSameKindOnAClip() {
    val half = 0.5
    TransitionEdge.entries.forEach { from ->
      val wipe = TransitionKind.Wipe(from)
      val into = layerEdgeSpanOf(wipe, from, LayerEdgeSense.In, half, 90)
      val out = layerEdgeSpanOf(wipe, from, LayerEdgeSense.Out, half, 90)
      into.length + out.length shouldBe 90
      if (from == TransitionEdge.Start ||
        from == TransitionEdge.Top
      ) {
        out.start shouldBe into.length
      } else {
        out.start shouldBe 0
      }
    }
  }

  @Test
  fun aPushDrawsAsASlideInASpan() {
    TransitionEdge.entries.forEach { from ->
      LayerEdgeSense.entries.forEach { sense ->
        layerEdgeSpanOf(TransitionKind.Push(from), from, sense, 1.0 / 3.0, 90) shouldBe
          layerEdgeSpanOf(TransitionKind.Slide(from), from, sense, 1.0 / 3.0, 90)
      }
    }
  }
}

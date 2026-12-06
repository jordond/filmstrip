package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.OverlayPixels
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test

class TransitionProgressTest {
  private val ten = 10L..19L

  @Test
  fun aLinearWindowGivesTheSlotsShareOfTheWholeIncludingItself() {
    transitionProgressAt(12, ten, Easing.Linear) shouldBe (3.0 / 10.0 plusOrMinus 1e-12)
    transitionProgressAt(16, ten, Easing.Linear) shouldBe (7.0 / 10.0 plusOrMinus 1e-12)
  }

  @Test
  fun theMixedCodeAtThoseSlotsIsTheRoundedWeight() {
    dissolvedCode(100, 200, transitionProgressAt(12, ten, Easing.Linear)) shouldBe (100 + 100 * 3 / 10)
    dissolvedCode(100, 200, transitionProgressAt(16, ten, Easing.Linear)) shouldBe (100 + 100 * 7 / 10)
  }

  @Test
  fun anEasedMiddleReadsTheCurveAtTheSameShare() {
    transitionProgressAt(14, ten, Easing.EaseIn) shouldBe Easing.EaseIn.paced(0.5)
    transitionProgressAt(14, ten, Easing.EaseOut) shouldBe Easing.EaseOut.paced(0.5)
    transitionProgressAt(14, ten, Easing.EaseInOut) shouldBe Easing.EaseInOut.paced(0.5)
  }

  @Test
  fun theLastSlotShowsTheLaterSideAlone() {
    transitionProgressAt(19, ten, Easing.EaseInOut) shouldBe 1.0
  }

  @Test
  fun beforeTheWindowIsZeroAndAfterItIsOne() {
    transitionProgressAt(9, ten, Easing.Linear) shouldBe 0.0
    transitionProgressAt(20, ten, Easing.Linear) shouldBe 1.0
  }

  @Test
  fun aOneSlotWindowIsTheLaterSideAtItsSlot() {
    transitionProgressAt(4, 4L..4L, Easing.EaseIn) shouldBe 1.0
    transitionProgressAt(3, 4L..4L, Easing.EaseIn) shouldBe 0.0
    transitionProgressAt(5, 4L..4L, Easing.EaseIn) shouldBe 1.0
  }

  @Test
  fun anEmptyWindowIsZeroBeforeItAndOneFromIt() {
    transitionProgressAt(4, 5L..4L, Easing.Linear) shouldBe 0.0
    transitionProgressAt(5, 5L..4L, Easing.Linear) shouldBe 1.0
  }

  @Test
  fun theMixAgreesWithTheOverlayBlendAtAQuarterAndThreeQuarters() {
    listOf(0.25, 0.75).forEach { share ->
      (0..255 step 5).forEach { from ->
        (0..255 step 7).forEach { to ->
          dissolvedCode(from, to, share) shouldBe OverlayPixels.sourceOver(from, to, share.toFloat())
        }
      }
    }
  }

  @Test
  fun aWipeEdgeAtAThirdOfAnOddExtentRoundsToTheNearestPixel() {
    wipeEdgePx(1.0 / 3.0, ODD) shouldBe 360
    wipeEdgePx(2.0 / 3.0, ODD) shouldBe 721
    wipeEdgePx(1.0 / 3.0, 7) shouldBe 2
    wipeEdgePx(2.0 / 3.0, 7) shouldBe 5
  }

  @Test
  fun aWipeEdgeIsNothingBeforeTheWindowAndTheWholeExtentAtItsLastSlot() {
    wipeEdgePx(transitionProgressAt(9, ten, Easing.Linear), ODD) shouldBe 0
    wipeEdgePx(transitionProgressAt(19, ten, Easing.Linear), ODD) shouldBe ODD
    slideOffsetPx(0.0, ODD) shouldBe 0
    slideOffsetPx(1.0, ODD) shouldBe ODD
  }

  @Test
  fun aHalfPixelEdgeRoundsUp() {
    wipeEdgePx(0.5, 7) shouldBe 4
    slideOffsetPx(0.5, 7) shouldBe 4
  }

  @Test
  fun aSlideOffsetAtAThirdOfAnOddExtentRoundsToTheNearestPixel() {
    slideOffsetPx(1.0 / 3.0, ODD) shouldBe 360
    slideOffsetPx(2.0 / 3.0, ODD) shouldBe 721
  }

  @Test
  fun aPushSeamSitsOnTheWipeEdgeAtEverySlot() {
    listOf(ODD, 1920, 7).forEach { extent ->
      (9L..20L).forEach { slot ->
        val progress = transitionProgressAt(slot, ten, Easing.EaseInOut)
        val incoming = slideOffsetPx(progress, extent)

        incoming shouldBe wipeEdgePx(progress, extent)
        incoming + (extent - incoming) shouldBe extent
      }
    }
  }

  @Test
  fun anEasedSlotReadsTheEdgeAtTheCurvesShare() {
    val progress = transitionProgressAt(12, ten, Easing.EaseIn)

    wipeEdgePx(progress, ODD) shouldBe wipeEdgePx(Easing.EaseIn.paced(0.3), ODD)
    wipeEdgePx(progress, ODD) shouldNotBe wipeEdgePx(transitionProgressAt(12, ten, Easing.Linear), ODD)
  }

  private companion object {
    const val ODD = 1081
  }
}

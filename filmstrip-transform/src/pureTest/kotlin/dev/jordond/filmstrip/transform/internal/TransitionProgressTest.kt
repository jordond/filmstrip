package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.OverlayPixels
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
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
}

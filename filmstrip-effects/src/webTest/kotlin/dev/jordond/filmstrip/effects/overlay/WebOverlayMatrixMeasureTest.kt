package dev.jordond.filmstrip.effects.overlay

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class WebOverlayMatrixMeasureTest {
  @Test
  fun chromeDecodesLimitedRangeBt709AndBt2020PastItsRounding() =
    runTest {
      val worst = WebOverlayMatrixTest().limitedRangeDrift()

      withClue("Chrome's limited range drift fell to $worst") {
        (worst > WebOverlayMatrixTest.CHROME_ROUNDING) shouldBe true
      }
    }
}

package dev.jordond.filmstrip.compose.overlay

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.effects.overlay.OverlayFrame
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

class OverlayPresentationTest {
  @Test
  fun eachCopyKeepsTheFieldsItDoesNotName() {
    val start = OverlayPresentation(opacity = 0.4f, visibleDuring = WINDOW, animation = ANIMATION)

    val animated = start.withAnimation(null)
    animated.opacity shouldBe 0.4f
    animated.visibleDuring shouldBe WINDOW

    val faded = start.withOpacity(0.7f)
    faded.visibleDuring shouldBe WINDOW
    faded.animation shouldBeSameInstanceAs ANIMATION

    val always = start.withVisibleDuring(null)
    always.opacity shouldBe 0.4f
    always.animation shouldBeSameInstanceAs ANIMATION
  }

  @Test
  fun theDefaultIsOpaqueForTheWholeCompositionAndStill() {
    OverlayPresentation.Default shouldBe OverlayPresentation(1f, null, null)
  }

  @Test
  fun anOpacityOutsideZeroToOneIsRefused() {
    for (opacity in listOf(-0.1f, 1.1f, Float.NaN)) {
      assertFailsWith<IllegalArgumentException> { OverlayPresentation(opacity = opacity) }
    }
  }

  private companion object {
    val WINDOW = TimeRange.of(1.seconds, 3.seconds)
    val ANIMATION = OverlayAnimation { OverlayFrame.Identity }
  }
}

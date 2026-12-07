package dev.jordond.filmstrip.media3.internal

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.route.LaneCompositorSettings
import dev.jordond.filmstrip.media3.internal.route.LaneDrawMode
import dev.jordond.filmstrip.media3.internal.route.LaneWindow
import dev.jordond.filmstrip.media3.internal.transition.ThroughFillMix
import dev.jordond.filmstrip.media3.internal.transition.geometryIn
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.everyTransitionKind
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test

class EveryTransitionKindTest {
  @Test
  fun everyKindDrawsInsideATwoInputWindow() {
    for (kind in everyTransitionKind) {
      val window = LaneWindow(SLOTS, SLOTS, Easing.Linear, kind, incomingLane = 1)
      val settings =
        LaneCompositorSettings(
          roles = emptyList(),
          windows = listOf(window),
          layers = emptyList(),
          lowerLaneSlots = emptyList(),
          frameRate = FrameRate.of(30),
          transfer = null,
        )

      withClue("$kind") {
        shouldNotThrowAny { settings.drawAt(MIDDLE, WIDTH, HEIGHT) }.mode shouldNotBe
          LaneDrawMode.Show
      }
    }
  }

  @Test
  fun everyKindHasAThroughFillGeometry() {
    for (kind in everyTransitionKind) {
      val mix = ThroughFillMix(progress = 0.5, colourIsLater = false, color = ArgbColor.Black, kind = kind)

      withClue("$kind") { shouldNotThrowAny { mix.geometryIn(WIDTH, HEIGHT) } }
    }
  }

  private companion object {
    const val WIDTH = 320
    const val HEIGHT = 180
    const val MIDDLE = 15L
    val SLOTS = 0L..29L
  }
}

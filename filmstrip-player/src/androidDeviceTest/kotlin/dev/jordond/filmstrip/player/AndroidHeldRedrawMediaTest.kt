package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.effects.filters.filters
import dev.jordond.filmstrip.effects.filters.vhs.TapeClock
import dev.jordond.filmstrip.effects.filters.vhs.Vhs
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AndroidHeldRedrawMediaTest {
  @Test
  fun aPausedWallTapeKeepsMovingOverTheHeldFrame() =
    onSurface(Vhs(clock = TapeClock.Wall)) { surface ->
      surface.seekAndAwait(HELD_AT)
      awaitOrFail("the seek's buffering to settle") { !surface.player.state.value.isStalled }
      delay(COMPOSITOR_LAG)
      val state = surface.player.state.value
      val events = surface.events.size
      val held = surface.player.currentPosition()

      var shown = surface.picture()
      repeat(PICTURES) { index ->
        val next = surface.pictureAfter(shown, MOVES_WITHIN)
        withClue("the tape stood still for $MOVES_WITHIN after $index pictures") { next shouldNotBe shown }
        shown = next
      }
      surface.player.currentPosition() shouldBe held
      surface.player.state.value shouldBe state
      withClue("a held redraw raised ${surface.events.drop(events)}") { surface.events.size shouldBe events }
    }

  @Test
  fun aPausedCompositionTapeHoldsStill() =
    onSurface(Vhs()) { surface ->
      surface.seekAndAwait(HELD_AT)

      val still =
        withTimeoutOrNull(MOVES_WITHIN) {
          while (surface.picturesDuring { delay(WINDOW) } != 0) Unit
          true
        }

      withClue("a tape on composition time kept moving under a paused preview for $MOVES_WITHIN") {
        still shouldBe true
      }
    }

  private fun onSurface(
    vhs: Vhs,
    body: suspend (ShuttleSurface) -> Unit,
  ) = runTest(timeout = TIMEOUT) {
    withContext(Dispatchers.Default) {
      withShuttleSurface(effects = listOf(vhs), configure = { filters() }, body = body)
    }
  }

  private companion object {
    val TIMEOUT: Duration = 3.minutes
    val HELD_AT: Duration = 6.seconds
    val WINDOW: Duration = 2.seconds

    val MOVES_WITHIN: Duration = 10.seconds

    val COMPOSITOR_LAG: Duration = if (runsOnEmulator) 250.milliseconds else Duration.ZERO
    const val PICTURES = 3
  }
}

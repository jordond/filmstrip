package dev.jordond.filmstrip.player

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import kotlin.random.Random
import kotlin.test.Test

class AndroidScrubLandingMediaTest {
  @Test
  fun everyScrubSeekOverASlowedClipShowsTheSlotItReports() {
    onHeldSurface(Case.Half) { rig ->
      rig.ready()
      val random = Random(SEED)
      val slots = List(SEEKS) { random.nextInt(FIRST_SLOT, LAST_SLOT) }
      val wrong = mutableListOf<String>()

      rig.player.beginScrub()
      slots.forEach { slot ->
        try {
          rig.scrubAndShow(slot)
        } catch (failed: AssertionError) {
          wrong += "slot $slot: ${failed.message}"
        }
      }
      rig.player.endScrub()

      withClue("${wrong.size} of $SEEKS scrub seeks showed another frame") { wrong.shouldBeEmpty() }
    }
  }

  private companion object {
    const val SEED = 11
    const val SEEKS = 30
    const val FIRST_SLOT = 2
    const val LAST_SLOT = 86
  }
}

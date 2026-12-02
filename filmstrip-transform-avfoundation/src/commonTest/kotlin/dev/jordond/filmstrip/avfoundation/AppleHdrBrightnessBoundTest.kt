package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.color.HLG_NOMINAL_PEAK_NITS
import dev.jordond.filmstrip.color.brightnessDisplayGain
import dev.jordond.filmstrip.color.hlgDisplayNitsFromScene
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import kotlin.math.abs
import kotlin.test.Test

class AppleHdrBrightnessBoundTest {
  @Test
  fun `each brightness bound is under half the miss of its nearest wrong reading`() {
    val dimmed = brightnessDisplayGain(DIM_QUARTER) / brightnessDisplayGain(DIM_HALF)
    assertCatches(DIM_QUARTER / DIM_HALF, dimmed, PQ_DIMMING_DRIFT, "a linear reading of the factor on PQ")
    assertCatches(DIM_QUARTER / DIM_HALF, dimmed, HLG_DIMMING_DRIFT, "a linear reading of the factor on HLG")
    assertCatches(onHlgScene(dimmed), dimmed, HLG_DIMMING_DRIFT, "the gain applied to HLG scene light")

    val brightened = brightnessDisplayGain(BRIGHTER)
    assertCatches(BRIGHTER, brightened, BRIGHTENING_DRIFT, "a linear reading of the factor above one")
  }

  private fun assertCatches(
    wrong: Float,
    expected: Float,
    drift: Float,
    what: String,
  ) {
    val miss = abs(wrong - expected) / expected
    withClue("$what lands $miss off $expected, inside twice the $drift bound that should catch it") {
      (miss > 2 * drift).shouldBeTrue()
    }
  }

  private fun onHlgScene(gain: Float): Float = hlgDisplayNitsFromScene(gain) / HLG_NOMINAL_PEAK_NITS
}

internal const val DIM_HALF = 0.5f
internal const val DIM_QUARTER = 0.25f
internal const val BRIGHTER = 1.5f

internal const val PQ_DIMMING_DRIFT = 0.02f

internal const val HLG_DIMMING_DRIFT = 0.02f

internal const val BRIGHTENING_DRIFT = 0.02f

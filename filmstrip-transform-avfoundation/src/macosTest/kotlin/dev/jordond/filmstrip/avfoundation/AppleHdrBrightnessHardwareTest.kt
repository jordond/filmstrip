package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.color.PQ_PEAK_NITS
import dev.jordond.filmstrip.color.brightnessDisplayGain
import dev.jordond.filmstrip.effects.color.brightness
import dev.jordond.filmstrip.media.HdrTransfer
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes

class AppleHdrBrightnessHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a factor moves light by the display gamma rather than linearly`() =
    runTest(timeout = TIMEOUT) {
      val source = hdrFixture(HdrTransfer.Pq)
      assertDimmed(source, PQ_DIMMING_DRIFT)
    }

  @Test
  fun `an HLG grade moves by the same gain a PQ one does`() =
    runTest(timeout = TIMEOUT) {
      val source = hdrFixture(HdrTransfer.Hlg)
      assertDimmed(source, HLG_DIMMING_DRIFT)
    }

  @Test
  fun `brightening a kept grade adds light until the format runs out`() =
    runTest(timeout = TIMEOUT) {
      val source = hdrFixture(HdrTransfer.Pq)
      val lit = exportedLight(source, 1f)
      val brightened = exportedLight(source, BRIGHTER)
      val gain = brightnessDisplayGain(BRIGHTER)
      val ceiling = PQ_PEAK_NITS * HEADROOM
      val (clipped, carried) = lit.indices.filter { lit[it] >= FLOOR_NITS }.partition { lit[it] * gain > ceiling }
      withClue("every channel of $lit runs past the ceiling at $BRIGHTER, so no gain was read") {
        carried.isNotEmpty().shouldBeTrue()
      }
      withClue("no channel of $lit reaches the ceiling at $BRIGHTER, so no clip was read") {
        clipped.isNotEmpty().shouldBeTrue()
      }

      carried.forEach { channel ->
        val expected = lit[channel] * gain
        withClue("channel $channel read ${brightened[channel]} nits, expected $expected from ${lit[channel]} at full") {
          (abs(brightened[channel] - expected) <= expected * BRIGHTENING_DRIFT).shouldBeTrue()
        }
      }
      clipped.forEach { channel ->
        withClue(
          "channel $channel asked for ${lit[channel] * gain} nits and read ${brightened[channel]}, short of the " +
            "format's own ceiling",
        ) {
          (brightened[channel] > lit[channel] && brightened[channel] >= ceiling).shouldBeTrue()
        }
      }
    }

  private suspend fun assertDimmed(
    source: String,
    drift: Float,
  ) {
    val half = exportedLight(source, DIM_HALF)
    val quarter = exportedLight(source, DIM_QUARTER)
    val expected = brightnessDisplayGain(DIM_QUARTER) / brightnessDisplayGain(DIM_HALF)

    half.litChannels().forEach { channel ->
      val ratio = quarter[channel] / half[channel]
      withClue(
        "channel $channel moved by $ratio, expected $expected between ${half[channel]} and ${quarter[channel]}",
      ) {
        (abs(ratio - expected) <= expected * drift).shouldBeTrue()
      }
    }
  }

  private suspend fun exportedLight(
    source: String,
    factor: Float,
  ): List<Float> = filmstrip.exportedGradeLight(source, at = "$factor") { brightness(factor) }

  private companion object {
    val TIMEOUT = 5.minutes

    const val HEADROOM = 0.9f
  }
}

package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.C
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.microseconds

class ClipPaceTest {
  @Test
  fun `a slot pace at one speed over many frames reports no change before its end`() {
    val positions = LongArray(FRAMES) { it * FRAME_US }
    val pace = SlotPace(framesOf(positions, positions.copyOf()), UNIT_SPEED_STEPS)

    pace.getNextSpeedChangeTimeUs(0L) shouldBe C.TIME_UNSET
    pace.getNextSpeedChangeTimeUs(positions[FRAMES / 2] + 1L) shouldBe C.TIME_UNSET
    pace.getSpeed(positions[FRAMES / 2]) shouldBe 1f
  }

  @Test
  fun `a slot pace reports only the frame its speed changes on and keeps each speed`() {
    val switch = FRAMES / 2
    val positions = LongArray(FRAMES) { if (it < switch) it * FRAME_US else (2L * it - switch) * FRAME_US }
    val written = LongArray(FRAMES) { it * FRAME_US }
    val pace = SlotPace(framesOf(positions, written), UNIT_SPEED_STEPS)

    pace.getNextSpeedChangeTimeUs(0L) shouldBe positions[switch]
    pace.getNextSpeedChangeTimeUs(positions[switch / 2]) shouldBe positions[switch]
    pace.getNextSpeedChangeTimeUs(positions[switch]) shouldBe C.TIME_UNSET
    pace.getSpeed(positions[switch / 2]) shouldBe 1f
    pace.getSpeed(positions[switch + switch / 2]) shouldBe 2f
  }

  private fun framesOf(
    positions: LongArray,
    written: LongArray,
  ): ShownFrames {
    val step = positions.last() - positions[positions.size - 2]
    return ShownFrames(
      opens = 0L.microseconds,
      closes = (positions.last() + step).microseconds,
      inputsUs = MicrosList(positions),
      outputsUs = MicrosList(written),
      lengthUs = written.last() + FRAME_US,
      shown = MicrosPairs(written, positions),
    )
  }

  private companion object {
    const val FRAMES = 1_000
    const val FRAME_US = 33_333L
  }
}

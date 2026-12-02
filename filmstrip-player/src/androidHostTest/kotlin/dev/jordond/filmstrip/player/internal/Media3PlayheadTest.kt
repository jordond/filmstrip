package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

class Media3PlayheadTest {
  @Test
  fun `a reading of the floored millisecond a seek was handed reports the slot it landed on`() {
    val landing = outputSlotTime(MID_SLOT, FrameRate.of(RATE))
    val handed = landing.toMediaMs()

    handed.milliseconds shouldBeLessThan landing
    playheadOf(handed, landing) shouldBe landing
  }

  @Test
  fun `a reading either side of that millisecond is reported as media3 gave it`() {
    val landing = outputSlotTime(MID_SLOT, FrameRate.of(RATE))
    val handed = landing.toMediaMs()

    playheadOf(handed + 1, landing) shouldBe (handed + 1).milliseconds
    playheadOf(handed - 1, landing) shouldBe (handed - 1).milliseconds
  }

  @Test
  fun `a slot on a whole millisecond reports that millisecond`() {
    val landing = outputSlotTime(WHOLE_SLOT, FrameRate.of(RATE))

    playheadOf(landing.toMediaMs(), landing) shouldBe landing
  }

  @Test
  fun `a player resting on the slot a held sample is written on reports the later slot it was seeked for`() {
    val written = outputSlotTime(MID_SLOT, FrameRate.of(RATE))
    val later = outputSlotTime(MID_SLOT + 1, FrameRate.of(RATE))

    playheadOf(written.toMediaMs(), later, mediaLanding = written) shouldBe later
    playheadOf(later.toMediaMs() + 1, later, mediaLanding = written) shouldBe (later.toMediaMs() + 1).milliseconds
  }

  @Test
  fun `a reading with no seek behind it is reported as media3 gave it`() {
    playheadOf(READING_MS, landing = null) shouldBe READING_MS.milliseconds
  }

  private companion object {
    const val RATE = 30

    const val MID_SLOT = 32L

    const val WHOLE_SLOT = 30L

    const val READING_MS = 1_234L
  }
}

package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.effect.FULL_SHUTTER
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ShutterTest {
  private fun timesAt(rate: Int): List<Duration> = (0..24).map { (it * 1_000_000L / rate).microseconds }

  @Test
  fun `a frame's motion is read from the last frame a whole shutter before it`() {
    mapOf(24 to 1, 25 to 1, 30 to 1, 60 to 1, 120 to 2, 240 to 4).forEach { (rate, back) ->
      shutterReference(timesAt(rate), shown = 12, clipStart = Duration.ZERO) shouldBe 12 - back
    }
  }

  @Test
  fun `a frame a tie short of the shutter still counts and one past the tie does not`() {
    val shown = 1.seconds
    val tie = shown - FULL_SHUTTER + NEAREST_FRAME_TIE

    shutterReference(listOf(Duration.ZERO, tie, shown), 2, Duration.ZERO) shouldBe 1
    shutterReference(listOf(950.milliseconds, tie + 1.microseconds, shown), 2, Duration.ZERO) shouldBe 0
  }

  @Test
  fun `a clip's first frame has no reference`() {
    val times = timesAt(30)

    shutterReference(times, 0, Duration.ZERO).shouldBeNull()
    shutterReference(times, 12, times[12]).shouldBeNull()
    shutterReference(times, 12, times[11] + 2.microseconds).shouldBeNull()
    shutterReference(times, 13, times[12] + NEAREST_FRAME_TIE) shouldBe 12
  }

  @Test
  fun `a frame after a gap has no reference`() {
    shutterReference(listOf(Duration.ZERO, SHUTTER_REACH), 1, Duration.ZERO) shouldBe 0
    shutterReference(listOf(Duration.ZERO, SHUTTER_REACH + 2.microseconds), 1, Duration.ZERO).shouldBeNull()
  }

  @Test
  fun `the blur is the share of the gap the shutter is open for`() {
    shutterScale(FULL_SHUTTER, 1.seconds, 1.seconds - FULL_SHUTTER * 2) shouldBe (0.5 plusOrMinus 1e-6)
    shutterScale(FULL_SHUTTER / 4, 1.seconds, 1.seconds - FULL_SHUTTER) shouldBe (0.25 plusOrMinus 1e-6)
  }
}

package dev.jordond.filmstrip.media3.internal.alpha

import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.CompositionClock
import dev.jordond.filmstrip.transform.internal.speedStepsOf
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AlphaSourceTimeTest {
  @Test
  fun `a clip two seconds in at double speed trimmed off 0_35 s shows source 1_55 s at composition 2_6 s`() {
    val clock = CompositionClock(2.seconds, steadySpeedSteps(2.0, 10.seconds))

    alphaSourceTimeUs(2_600_000L, clock, 350.milliseconds) shouldBe 1_550_000L
  }

  @Test
  fun `the source time lands back on the composition time through the clock`() {
    val clock = CompositionClock(2.seconds, steadySpeedSteps(2.0, 10.seconds))

    for (compositionUs in listOf(2_000_000L, 2_333_333L, 2_600_000L, 3_100_000L)) {
      val sourceUs = alphaSourceTimeUs(compositionUs, clock, TRIM)
      val back = clock.compositionTimeOf((sourceUs - TRIM.inWholeMicroseconds).microseconds).inWholeMicroseconds

      back shouldBeInRange (compositionUs - 1)..(compositionUs + 1)
    }
  }

  @Test
  fun `the middle step of a speed ramp maps through the clock too`() {
    val steps = speedStepsOf(RAMP, Duration.ZERO, 2.seconds, FrameRate.of(30))
    val clock = CompositionClock(2.seconds, steps)

    for (itemUs in listOf(700_000L, 1_000_000L, 1_300_000L)) {
      val compositionUs = clock.compositionTimeOf(itemUs.microseconds).inWholeMicroseconds
      val sourceUs = alphaSourceTimeUs(compositionUs, clock, TRIM)

      sourceUs shouldBeInRange (TRIM.inWholeMicroseconds + itemUs - 1)..(TRIM.inWholeMicroseconds + itemUs + 1)
    }
  }

  private companion object {
    val TRIM = 350.milliseconds
    val RAMP =
      ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, 1.0), SpeedPoint(1.seconds, 0.25), SpeedPoint(2.seconds, 1.0)))
  }
}

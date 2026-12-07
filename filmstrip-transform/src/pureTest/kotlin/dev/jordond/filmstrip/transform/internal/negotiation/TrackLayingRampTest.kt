package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.sourceTimeAfter
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.speedStepsOf
import io.kotest.matchers.shouldBe
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class TrackLayingRampTest {
  private val fixture = PlannerFixture()

  @Test
  fun `a ramped clip lays the steps of its ramp over its source window`() {
    val clip =
      fixture.clip(duration = 6.seconds, trim = TimeRange.of(1.seconds, 4.seconds)).withSpeed(RAMP)
    val length = outputLengthOf(1.seconds, 4.seconds, RAMP)

    val laid =
      fixture
        .layer(listOf(clip))
        .lay(Track(listOf(clip)), fixture.windows(clip), length, layer = null)
        .track.clips
        .single()

    laid.speed shouldBe speedStepsOf(RAMP, 1.seconds, 4.seconds, loweringTarget().frameRate)
    laid.outputDuration shouldBe length
    laid.end shouldBe 4.seconds
  }

  @Test
  fun `a ramped pass cut short ends where the ramp reaches the end of the run`() {
    val clip =
      fixture.clip(duration = 6.seconds, trim = TimeRange.of(1.seconds, 4.seconds)).withSpeed(RAMP)
    val run = 2.seconds + 170.milliseconds

    val laid =
      fixture
        .layer(listOf(clip))
        .lay(Track(listOf(clip)), fixture.windows(clip), run, layer = null)
        .track.clips
        .single()

    laid.end shouldBe sourceTimeAfter(1.seconds, run, RAMP)
    laid.speed shouldBe speedStepsOf(RAMP, 1.seconds, laid.end, loweringTarget().frameRate)
    laid.span shouldBe TimeRange.of(Duration.ZERO, run)
  }

  @Test
  fun `a looping ramped clip lays its ramp again on every pass`() {
    val clip =
      fixture.clip(duration = 6.seconds, trim = TimeRange.of(1.seconds, 2.seconds)).withSpeed(RAMP)

    val passes =
      fixture
        .layer(listOf(clip))
        .lay(Track(listOf(clip), looping = true), fixture.windows(clip), 5.seconds, layer = null)
        .track.clips

    passes.size shouldBe ceil(5.seconds / checkNotNull(clip.duration)).toInt()
    passes.dropLast(1).forEach { it.speed shouldBe passes.first().speed }
    passes.first().speed shouldBe speedStepsOf(RAMP, 1.seconds, 2.seconds, loweringTarget().frameRate)
  }
}

private val RAMP = ClipSpeed.Ramp(listOf(SpeedPoint(1.5.seconds, 1.0), SpeedPoint(3.seconds, 0.4)))

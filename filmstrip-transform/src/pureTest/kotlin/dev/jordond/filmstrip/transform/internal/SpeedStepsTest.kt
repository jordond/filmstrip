package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.sourceOffsetAt
import dev.jordond.filmstrip.edit.sourceTimeAfter
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

@OptIn(InternalFilmstripApi::class)
class SpeedStepsTest {
  private val slowing = ClipSpeed.Ramp(listOf(SpeedPoint(1.seconds, 1.0), SpeedPoint(3.seconds, 0.25)))

  private fun strideOf(rate: FrameRate): Long =
    (SPEED_RAMP_STEP.toDouble(DurationUnit.SECONDS) * rate.toDouble()).roundToLong().coerceAtLeast(1)

  @Test
  fun `a constant speed is one step with the bare arithmetic`() {
    val steps = speedStepsOf(ClipSpeed.Constant(1.5), 2.seconds, 5.seconds, FrameRate.of(30))
    steps.steps shouldBe listOf(SpeedStep(Duration.ZERO, 3.seconds, Duration.ZERO, 2.seconds, 1.5))
    steps.constantFactor shouldBe 1.5
    listOf(0.7.seconds + 3.nanoseconds, (-10).milliseconds).forEach { offset ->
      steps.sourceOffsetAt(offset) shouldBe sourceOffsetAt(offset, 1.5)
    }
  }

  @Test
  fun `a ramp joins on the curve every whole step of slots`() {
    listOf(FrameRate.of(30), FrameRate.of(24_000, 1_001)).forEach { rate ->
      val from = 0.5.seconds
      val to = 4.seconds
      val steps = speedStepsOf(slowing, from, to, rate).steps
      val stride = strideOf(rate)
      steps.last().outputTo shouldBe outputLengthOf(from, to, slowing)
      steps.last().sourceTo shouldBe to - from
      steps.zipWithNext().forEach { (before, after) ->
        before.outputTo shouldBe after.outputFrom
        before.sourceTo shouldBe after.sourceFrom
        val slots = (after.outputFrom.inWholeMicroseconds * rate.toDouble() / 1_000_000).roundToLong()
        (slots % stride) shouldBe 0L
        after.outputFrom shouldBe outputSlotTime(slots, rate)
        after.sourceFrom shouldBe sourceTimeAfter(from, after.outputFrom, slowing) - from
      }
    }
  }

  @Test
  fun `a ramp's steady stretches are one step each at their own factor`() {
    val steps = speedStepsOf(slowing, Duration.ZERO, 4.seconds, FrameRate.of(30)).steps
    steps.first().factor shouldBe 1.0
    steps.first().sourceTo shouldBe 1.seconds
    steps.last().factor shouldBe 0.25
    steps.count { it.factor == 1.0 } shouldBe 1
    steps.count { it.factor == 0.25 } shouldBe 1
    val middle = steps.single { it.sourceFrom <= 2.seconds && it.sourceTo > 2.seconds }
    val expected = (middle.sourceTo - middle.sourceFrom) / (middle.outputTo - middle.outputFrom)
    middle.factor shouldBe expected
  }

  @Test
  fun `an offset round trips through the steps in the middle of a step`() {
    val steps = speedStepsOf(slowing, Duration.ZERO, 4.seconds, FrameRate.of(30))
    listOf(1.7.seconds + 11.nanoseconds, 2.43.seconds).forEach { source ->
      val back = steps.sourceOffsetAt(steps.outputOffsetAt(source))
      abs((back - source).inWholeNanoseconds) shouldBeLessThanOrEqual 2
    }
  }

  @Test
  fun `a ramp of one factor is one constant step`() {
    val flat = ClipSpeed.Ramp(listOf(SpeedPoint(1.seconds, 2.0), SpeedPoint(3.seconds, 2.0)))
    speedStepsOf(flat, Duration.ZERO, 4.seconds, FrameRate.of(30)).constantFactor shouldBe 2.0
  }
}

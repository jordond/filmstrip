package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

@OptIn(InternalFilmstripApi::class)
class ClipSpeedRampTest {
  private val slowing = ClipSpeed.Ramp(listOf(SpeedPoint(1.seconds, 1.0), SpeedPoint(3.seconds, 0.25)))

  private fun Duration.nanosFrom(other: Duration): Long = abs((this - other).inWholeNanoseconds)

  private fun linearFactorAt(seconds: Double): Double = 1.0 - 0.375 * (seconds - 1.0)

  private fun linearOutputSeconds(
    from: Double,
    to: Double,
  ): Double = ln(linearFactorAt(from) / linearFactorAt(to)) / 0.375

  @Test
  fun `a constant speed reads the bare length arithmetic to the nanosecond`() {
    listOf(0.75, 3.0, 7.5).forEach { factor ->
      val speed = ClipSpeed.Constant(factor)
      val from = 1.seconds + 333.milliseconds
      val to = 6.seconds + 123_456_789.nanoseconds
      outputLengthOf(from, to, speed) shouldBe outputLengthOf(to - from, factor)
      sourceTimeAfter(from, 2.seconds + 7.nanoseconds, speed) shouldBe
        from + sourceLengthOf(2.seconds + 7.nanoseconds, factor)
    }
  }

  @Test
  fun `a linear ramp reads its integral in the middle of the ramp`() {
    val expected = linearOutputSeconds(1.7, 2.3)
    val read = outputLengthOf(1.7.seconds, 2.3.seconds, slowing).toDouble(DurationUnit.SECONDS)
    abs(read - expected) * 1e9 shouldBeLessThanOrEqual 1_000.0
  }

  @Test
  fun `a ramp holds its first factor before its first point and its last after its last`() {
    val expected = 1.0 + linearOutputSeconds(1.0, 3.0) + 1.0 / 0.25
    val read = outputLengthOf(Duration.ZERO, 4.seconds, slowing).toDouble(DurationUnit.SECONDS)
    abs(read - expected) * 1e9 shouldBeLessThanOrEqual 1_000.0
  }

  @Test
  fun `an eased ramp reads its integral against a fine trapezoid`() {
    val eased =
      ClipSpeed.Ramp(listOf(SpeedPoint(1.seconds, 2.0, Easing.EaseInOut), SpeedPoint(3.seconds, 0.5)))
    val steps = 200_000
    val from = 1.4
    val to = 2.6
    val width = (to - from) / steps

    fun factorAt(seconds: Double): Double {
      val t = (seconds - 1.0) / 2.0
      val paced = if (t < 0.5) 2 * t * t else (4 - 2 * t) * t - 1
      return 2.0 + (0.5 - 2.0) * paced
    }
    var expected = 0.0
    for (index in 0 until steps) {
      val a = from + index * width
      expected += (1 / factorAt(a) + 1 / factorAt(a + width)) / 2 * width
    }
    val read = outputLengthOf(from.seconds, to.seconds, eased).toDouble(DurationUnit.SECONDS)
    abs(read - expected) * 1e9 shouldBeLessThanOrEqual 1_000.0
  }

  @Test
  fun `a source time round trips through its output length in the middle of a ramp`() {
    val from = 1.6.seconds
    listOf(1.9.seconds, 2.5.seconds + 17.nanoseconds, 3.4.seconds).forEach { to ->
      sourceTimeAfter(from, outputLengthOf(from, to, slowing), slowing).nanosFrom(to) shouldBeLessThanOrEqual 2
    }
  }

  @Test
  fun `a ramp of one factor reads that factor's constant arithmetic`() {
    val flat = ClipSpeed.Ramp(listOf(SpeedPoint(1.seconds, 1.5), SpeedPoint(2.seconds, 1.5)))
    outputLengthOf(0.5.seconds, 2.5.seconds, flat) shouldBe outputLengthOf(2.seconds, 1.5)
  }

  @Test
  fun `a ramp refuses one point and points out of order and a factor out of range`() {
    assertFailsWith<IllegalArgumentException> { ClipSpeed.Ramp(listOf(SpeedPoint(1.seconds, 1.0))) }
    assertFailsWith<IllegalArgumentException> {
      ClipSpeed.Ramp(listOf(SpeedPoint(1.seconds, 1.0), SpeedPoint(1.seconds, 2.0)))
    }
    assertFailsWith<IllegalArgumentException> {
      ClipSpeed.Ramp(listOf(SpeedPoint(2.seconds, 1.0), SpeedPoint(1.seconds, 2.0)))
    }
    assertFailsWith<IllegalArgumentException> { SpeedPoint((-1).seconds, 1.0) }
    assertFailsWith<IllegalArgumentException> { SpeedPoint(1.seconds, 33.0) }
  }

  @Test
  fun `a constant speed refuses a factor outside the range and normal plays at one`() {
    assertFailsWith<IllegalArgumentException> { ClipSpeed.Constant(0.0) }
    assertFailsWith<IllegalArgumentException> { ClipSpeed.Constant(Double.NaN) }
    assertFailsWith<IllegalArgumentException> { ClipSpeed.Constant(32.5) }
    ClipSpeed.Constant(CLIP_SPEED_RANGE.start).factor shouldBe CLIP_SPEED_RANGE.start
    ClipSpeed.Normal shouldBe ClipSpeed.Constant(1.0)
  }

  @Test
  fun `a ramped clip runs the ramp's output length over its trim`() {
    val clip = Clip(MediaSource.ofPath("clip.mp4"), TimeRange.of(1.2.seconds, 3.7.seconds), speed = slowing)
    clip.duration shouldBe outputLengthOf(1.2.seconds, 3.7.seconds, slowing)
  }

  @Test
  fun `a factor reads the same as its constant speed on a clip`() {
    val clip = Clip(MediaSource.ofPath("clip.mp4"), TimeRange.of(1.seconds, 4.seconds))
    clip.withSpeed(2.0) shouldBe clip.withSpeed(ClipSpeed.Constant(2.0))
    clipOf(clip.source) { speed(2.0) } shouldBe clipOf(clip.source) { speed(ClipSpeed.Constant(2.0)) }
  }
}

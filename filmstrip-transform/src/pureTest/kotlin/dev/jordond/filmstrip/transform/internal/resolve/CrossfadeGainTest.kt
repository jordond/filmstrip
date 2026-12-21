package dev.jordond.filmstrip.transform.internal.resolve

import dev.jordond.filmstrip.edit.AudioCrossfade
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

class CrossfadeGainTest {
  private val window = 3.seconds
  private val tolerance = ResolvedGain.PRODUCT_TOLERANCE

  @Test
  fun equalPowerRisesAlongASineAtAThirdAndAHalf() {
    val rising = crossfadeGainOf(AudioCrossfade.EqualPower, window, rising = true)

    listOf(1.0 / 3.0, 0.5).forEach { share ->
      rising.gainAt(window * share) shouldBe (sin(PI / 2 * share).toFloat() plusOrMinus tolerance)
    }
  }

  @Test
  fun equalPowerFallsAlongACosineAtAThirdAndAHalf() {
    val falling = crossfadeGainOf(AudioCrossfade.EqualPower, window, rising = false)

    listOf(1.0 / 3.0, 0.5).forEach { share ->
      falling.gainAt(window * share) shouldBe (cos(PI / 2 * share).toFloat() plusOrMinus tolerance)
    }
  }

  @Test
  fun equalPowerStaysWithinToleranceAcrossTheWholeWindow() {
    val rising = crossfadeGainOf(AudioCrossfade.EqualPower, window, rising = true)
    val falling = crossfadeGainOf(AudioCrossfade.EqualPower, window, rising = false)

    (0..200).forEach { step ->
      val share = step / 200.0
      rising.gainAt(window * share) shouldBe (sin(PI / 2 * share).toFloat() plusOrMinus tolerance)
      falling.gainAt(window * share) shouldBe (cos(PI / 2 * share).toFloat() plusOrMinus tolerance)
    }
  }

  @Test
  fun equalPowerIsEighteenChordsThatSpanTheWindow() {
    val rising = crossfadeGainOf(AudioCrossfade.EqualPower, window, rising = true)

    rising.segments.size shouldBe 18
    rising.start shouldBe Duration.ZERO
    rising.end shouldBe window
    rising.gainAt(Duration.ZERO) shouldBe 0f
    rising.gainAt(window) shouldBe 1f
  }

  @Test
  fun linearIsOneSegmentAtAThirdAndAHalf() {
    val rising = crossfadeGainOf(AudioCrossfade.Linear, window, rising = true)
    val falling = crossfadeGainOf(AudioCrossfade.Linear, window, rising = false)

    rising.segments.size shouldBe 1
    rising.gainAt(window / 3) shouldBe (1f / 3f plusOrMinus tolerance)
    falling.gainAt(window / 2) shouldBe (0.5f plusOrMinus tolerance)
  }

  @Test
  fun cutFallingReadsOneThenZeroAroundTheMiddle() {
    val falling = crossfadeGainOf(AudioCrossfade.Cut, 1.seconds, rising = false)

    falling.gainAt(250.milliseconds) shouldBe 1f
    falling.gainAt(500.milliseconds - 1.nanoseconds) shouldBe 1f
    falling.gainAt(500.milliseconds) shouldBe 0f
    falling.gainAt(750.milliseconds) shouldBe 0f
  }

  @Test
  fun cutRisingReadsZeroThenOneAroundTheMiddle() {
    val rising = crossfadeGainOf(AudioCrossfade.Cut, 1.seconds, rising = true)

    rising.gainAt(250.milliseconds) shouldBe 0f
    rising.gainAt(500.milliseconds - 1.nanoseconds) shouldBe 0f
    rising.gainAt(500.milliseconds) shouldBe 1f
    rising.gainAt(750.milliseconds) shouldBe 1f
  }

  @Test
  fun cutSidesSumToOneEverywhereWeLook() {
    val rising = crossfadeGainOf(AudioCrossfade.Cut, 1.seconds, rising = true)
    val falling = crossfadeGainOf(AudioCrossfade.Cut, 1.seconds, rising = false)

    listOf(250.milliseconds, 500.milliseconds - 1.nanoseconds, 500.milliseconds, 750.milliseconds).forEach { time ->
      rising.gainAt(time) + falling.gainAt(time) shouldBe 1f
    }
  }

  @Test
  fun cutIsTwoFlatSegments() {
    crossfadeGainOf(AudioCrossfade.Cut, 1.seconds, rising = true).segments.all { it.isFlat } shouldBe true
  }
}

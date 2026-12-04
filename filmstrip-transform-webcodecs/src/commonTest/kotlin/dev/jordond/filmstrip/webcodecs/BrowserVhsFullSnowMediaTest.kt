package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.filters.tape.TapePictureParams
import dev.jordond.filmstrip.effects.filters.tape.TapePictureRamp
import dev.jordond.filmstrip.effects.filters.tape.TapePictureSignal
import dev.jordond.filmstrip.effects.filters.tape.TapeSettle
import dev.jordond.filmstrip.effects.filters.vhs.Tracking
import dev.jordond.filmstrip.effects.filters.vhs.Vhs
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.motion.Easing
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

class BrowserVhsFullSnowMediaTest : BrowserTapePictureFrames() {
  @Test
  fun snowOverTheWholeFrameLandsOnTheSignalAtHalfAndAtWhole() =
    runTest {
      val clip = rampClip()
      val picture = drawn(edit(Clip(clip)))

      listOf(HALF, WHOLE).forEach { look ->
        val params = TapePictureParams.of(look)
        params.snow shouldBe look.snow.toDouble()
        withClue("snow ${look.snow}") {
          worstCodes(drawn(edit(Clip(clip), listOf(look))), picture, look) shouldBeLessThan SIGNAL_CODES
        }
      }
    }

  @Test
  fun aBandSnowsHarderThanTheFramesSnowAndTheFrameSnowsPastIt() =
    runTest {
      val clip = rampClip()
      val params = TapePictureParams.of(UNDER_BAND)
      val weights =
        (0 until HEIGHT).map { y ->
          TapePictureSignal.snowAt(UNDER_BAND.seed, TICK, TapePictureSignal.virtualRow(y, HEIGHT), 0.5, params).weight
        }

      weights.max() shouldBeGreaterThan UNDER_BAND.snow * 2.0
      weights.min() shouldBe params.snow
      worstCodes(drawn(edit(Clip(clip), listOf(UNDER_BAND))), drawn(edit(Clip(clip))), UNDER_BAND) shouldBeLessThan
        SIGNAL_CODES
    }

  @Test
  fun snowThatSettlesOutReadsTheSignalAtTheStartTheMiddleAndTheEndOfItsSettle() =
    runTest {
      val clip = rampClip()
      val ramp = TapePictureRamp.of(SETTLING, TimeRange(Duration.ZERO)).shouldNotBeNull()
      val snows = mutableListOf<Double>()

      SETTLE_SLOTS.forEach { slot ->
        val time = outputSlotTime(slot, FrameRate.of(FRAME_RATE))
        val tick = TapePictureSignal.tickAt(time.toDouble(DurationUnit.SECONDS))
        val params = SETTLING.pictureParams(ramp.levelAt(tick), Duration.ZERO)
        snows += params.snow

        withClue("slot $slot") {
          worstCodes(
            drawn(edit(Clip(clip), listOf(SETTLING)), at = time),
            drawn(edit(Clip(clip)), at = time),
            SETTLING,
            tick,
            params,
          ) shouldBeLessThan SIGNAL_CODES
        }
      }
      snows[0] shouldBe 1.0
      snows[1] shouldBeGreaterThan 0.3
      snows[1] shouldBeLessThan 0.7
      snows[2] shouldBe 0.0
    }
}

private val HALF = Vhs(tracking = Tracking.Off, snow = 0.5f)
private val WHOLE = Vhs(tracking = Tracking.Off, snow = 1f)
private val UNDER_BAND =
  Vhs(tracking = Tracking.Rolling(BrowserTapePictureFrames.READ_TIME * 2, height = 0.3f, snow = 0.9f), snow = 0.3f)

private val SETTLING =
  Vhs(intensity = 0f, tracking = Tracking.Off, settle = TapeSettle(1f, 200.milliseconds, Easing.Linear), snow = 1f)
private val SETTLE_SLOTS = listOf(0L, 3L, 9L)

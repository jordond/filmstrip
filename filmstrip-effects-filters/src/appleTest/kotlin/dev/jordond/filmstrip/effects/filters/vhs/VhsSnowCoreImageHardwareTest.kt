package dev.jordond.filmstrip.effects.filters.vhs

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effects.filters.tape.TapePictureFrame
import dev.jordond.filmstrip.effects.filters.tape.TapePictureParams
import dev.jordond.filmstrip.effects.filters.tape.TapePictureSignal
import dev.jordond.filmstrip.effects.filters.tape.TapeSettle
import dev.jordond.filmstrip.motion.Easing
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class VhsSnowCoreImageHardwareTest {
  @Test
  fun `snow over the whole frame lands on the signal at half and at whole`() {
    listOf(HALF, WHOLE).forEach { look ->
      TapePictureParams.of(look).snow shouldBe look.snow.toDouble()
      val frame = drawn(look, ramp(WIDTH, HEIGHT), WIDTH, HEIGHT)
      withClue("snow ${look.snow}") {
        ROWS.forEach { y -> assertRowMatches(frame, look, y, HEIGHT, WIDTH, ::rampTexel) }
      }
    }
  }

  @Test
  fun `a band snows harder than the frame's snow and the frame snows past it`() {
    val params = TapePictureParams.of(UNDER_BAND)
    val tick = TapePictureSignal.tickAt(SECONDS)
    val weights =
      (0 until HEIGHT).map { y ->
        TapePictureSignal.snowAt(UNDER_BAND.seed, tick, TapePictureSignal.virtualRow(y, HEIGHT), 0.5, params).weight
      }
    val frame = drawn(UNDER_BAND, ramp(WIDTH, HEIGHT), WIDTH, HEIGHT)

    weights.max() shouldBeGreaterThan UNDER_BAND.snow * 2.0
    weights.min() shouldBe params.snow
    (0 until HEIGHT step HEIGHT / 24).forEach { y ->
      assertRowMatches(frame, UNDER_BAND, y, HEIGHT, WIDTH, ::rampTexel)
    }
  }

  @Test
  fun `snow that settles out reads the signal at the start the middle and the end of its settle`() {
    val snows = SETTLE_SECONDS.map { TapePictureFrame.of(SETTLING, it, SETTLE_SPAN, null).params.snow }

    snows[0] shouldBe 1.0
    snows[1] shouldBeGreaterThan 0.3
    snows[1] shouldBeLessThan 0.7
    snows[2] shouldBe 0.0
    SETTLE_SECONDS.forEach { seconds ->
      val frame = drawn(SETTLING, ramp(WIDTH, HEIGHT), WIDTH, HEIGHT, seconds, SETTLE_SPAN)
      withClue("at $seconds s") {
        ROWS.forEach { y ->
          assertRowMatches(frame, SETTLING, y, HEIGHT, WIDTH, ::rampTexel, seconds = seconds, span = SETTLE_SPAN)
        }
      }
    }
  }
}

private val HALF = Vhs(tracking = Tracking.Off, snow = 0.5f)
private val WHOLE = Vhs(tracking = Tracking.Off, snow = 1f)
private val UNDER_BAND = Vhs(tracking = Tracking.Rolling(1.seconds, height = 0.3f, snow = 0.9f), snow = 0.3f)
private val ROWS = listOf(0, 40, HEIGHT / 2, HEIGHT - 3, HEIGHT - 1)

private val SETTLE_SPAN = TimeRange(0.seconds, 2.seconds)
private val SETTLE_SECONDS = listOf(0.0, 0.5, 1.5)
private val SETTLING =
  Vhs(intensity = 0f, tracking = Tracking.Off, settle = TapeSettle(1f, 1.seconds, Easing.Linear), snow = 1f)

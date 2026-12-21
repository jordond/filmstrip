package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.clipOf
import dev.jordond.filmstrip.effects.filters.tape.TapePictureParams
import dev.jordond.filmstrip.effects.filters.tape.TapePictureRamp
import dev.jordond.filmstrip.effects.filters.tape.TapePictureSignal
import dev.jordond.filmstrip.effects.filters.tape.TapeSettle
import dev.jordond.filmstrip.effects.filters.vhs.Tracking
import dev.jordond.filmstrip.effects.filters.vhs.Vhs
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.VHS_CHROMA_CODES
import dev.jordond.filmstrip.ffmpeg.support.VHS_HEIGHT
import dev.jordond.filmstrip.ffmpeg.support.VHS_LUMA_CODES
import dev.jordond.filmstrip.ffmpeg.support.VHS_ROWS_READ
import dev.jordond.filmstrip.ffmpeg.support.VHS_WIDTH
import dev.jordond.filmstrip.ffmpeg.support.Yuv420Frame
import dev.jordond.filmstrip.ffmpeg.support.chromaPlanesOf
import dev.jordond.filmstrip.ffmpeg.support.formPlanes
import dev.jordond.filmstrip.ffmpeg.support.lumaPlaneOf
import dev.jordond.filmstrip.ffmpeg.support.rampAt
import dev.jordond.filmstrip.ffmpeg.support.tickOf
import dev.jordond.filmstrip.motion.Easing
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FfmpegVhsFullSnowMediaTest {
  private val draw = FilterFrames()

  @Test
  fun `snow over the whole frame lands on the signal at half and at whole`() =
    runBlocking<Unit> {
      listOf(HALF, WHOLE).forEach { look ->
        val params = TapePictureParams.of(look)
        TapePictureSignal.snowWeight(0.0, params) shouldBe params.snow
        params.snow shouldBe look.snow.toDouble()
        val composition = draw.composition(listOf(clip()), listOf(look))
        listOf(false, true).forEach { live ->
          val frame = frameOf(draw.formPlanes(composition, READ_SLOT + 1, live = live), READ_SLOT)
          withClue("snow ${look.snow} live $live") { assertReadsSignal(frame, look, READ_SLOT, params) }
        }
      }
    }

  @Test
  fun `half snow moves the picture where the band has none`() =
    runBlocking<Unit> {
      val tick = tickOf(READ_SLOT)
      val rows = (0 until VHS_HEIGHT step VHS_HEIGHT / VHS_ROWS_READ)
      val moved =
        rows.sumOf { y ->
          COLUMNS.count { column ->
            val snowed = lumaPlaneOf(HALF, tick, column, y, ::rampAt)
            abs(snowed - lumaPlaneOf(Vhs(tracking = Tracking.Off), tick, column, y, ::rampAt)) > SNOW_SHOWS_CODES
          }
        }

      moved shouldBeGreaterThan rows.count() * COLUMNS.count() / 4
    }

  @Test
  fun `a band snows harder than the frame's snow and the frame snows past it`() =
    runBlocking<Unit> {
      val params = TapePictureParams.of(UNDER_BAND)
      val tick = tickOf(READ_SLOT)
      val weights =
        (0 until VHS_HEIGHT).map { y ->
          val row = TapePictureSignal.virtualRow(y, VHS_HEIGHT)
          TapePictureSignal.snowAt(UNDER_BAND.seed, tick, row, 0.5, params).weight
        }
      weights.max() shouldBeGreaterThan UNDER_BAND.snow * 2.0
      weights.min() shouldBe params.snow

      val composition = draw.composition(listOf(clip()), listOf(UNDER_BAND))
      listOf(false, true).forEach { live ->
        val frame = frameOf(draw.formPlanes(composition, READ_SLOT + 1, live = live), READ_SLOT)
        withClue("live $live") { assertReadsSignal(frame, UNDER_BAND, READ_SLOT, params) }
      }
    }

  @Test
  fun `snow that settles out reads the signal at the start the middle and the end of its settle`() =
    runBlocking<Unit> {
      val composition = draw.composition(listOf(clip()), listOf(SETTLING))
      val ramp = TapePictureRamp.of(SETTLING, TimeRange(Duration.ZERO)).shouldNotBeNull()
      val snows = SETTLE_SLOTS.map { SETTLING.pictureParams(ramp.levelAt(tickOf(it)), Duration.ZERO).snow }

      snows.first() shouldBe 1.0
      snows[1] shouldBeGreaterThan 0.3
      snows[1] shouldBeLessThan 0.7
      snows[2] shouldBe 0.0
      snows[3] shouldBe 0.0
      listOf(false, true).forEach { live ->
        val planes = draw.formPlanes(composition, SETTLE_SLOTS.last() + 1, live = live)
        SETTLE_SLOTS.forEach { slot ->
          val params = SETTLING.pictureParams(ramp.levelAt(tickOf(slot)), Duration.ZERO)
          withClue("live $live slot $slot") { assertReadsSignal(frameOf(planes, slot), SETTLING, slot, params) }
        }
      }
    }

  private fun assertReadsSignal(
    frame: Yuv420Frame,
    look: Vhs,
    slot: Int,
    params: TapePictureParams,
  ) {
    val tick = tickOf(slot)
    val rows = (0 until VHS_HEIGHT step VHS_HEIGHT / VHS_ROWS_READ) + (VHS_HEIGHT - 1)
    rows.forEach { y ->
      COLUMNS.forEach { column ->
        val luma = lumaPlaneOf(look, tick, column, y, ::rampAt, params = params)
        withClue("row $y column $column") { abs(frame.luma(column, y) - luma) shouldBeLessThan VHS_LUMA_CODES }
      }
      CHROMA_COLUMNS.forEach { column ->
        val want = chromaPlanesOf(look, tick, column, y / 2, ::rampAt, params)
        withClue("chroma row ${y / 2} column $column") {
          abs(frame.cb(column, y / 2) - want[0]) shouldBeLessThan VHS_CHROMA_CODES
          abs(frame.cr(column, y / 2) - want[1]) shouldBeLessThan VHS_CHROMA_CODES
        }
      }
    }
  }

  private fun clip() = draw.clipOf(VHS_WIDTH, VHS_HEIGHT, ::rampAt)

  private fun frameOf(
    frames: ByteArray,
    slot: Int,
  ): Yuv420Frame {
    val bytes = VHS_WIDTH * VHS_HEIGHT * 3 / 2
    return Yuv420Frame(VHS_WIDTH, VHS_HEIGHT, frames.copyOfRange(bytes * slot, bytes * (slot + 1)))
  }

  private companion object {
    const val READ_SLOT = 12
    const val SNOW_SHOWS_CODES = 8.0
    val COLUMNS = 16 until VHS_WIDTH - 16 step 8
    val CHROMA_COLUMNS = 8 until VHS_WIDTH / 2 - 8 step 8

    val HALF = Vhs(tracking = Tracking.Off, snow = 0.5f)
    val WHOLE = Vhs(tracking = Tracking.Off, snow = 1f)
    val UNDER_BAND = Vhs(tracking = Tracking.Rolling(2.seconds, height = 0.3f, snow = 0.9f), snow = 0.3f)

    val SETTLING =
      Vhs(intensity = 0f, tracking = Tracking.Off, settle = TapeSettle(1f, 400.milliseconds, Easing.Linear), snow = 1f)
    val SETTLE_SLOTS = listOf(0, 6, 12, 15)
  }
}

package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.effects.geometry.regionAt
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.ffmpeg.support.FILTER_RATE
import dev.jordond.filmstrip.ffmpeg.support.FULL_CODE
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.PAN_EXPORT_SPEC
import dev.jordond.filmstrip.ffmpeg.support.assertRamp
import dev.jordond.filmstrip.ffmpeg.support.channelAt
import dev.jordond.filmstrip.ffmpeg.support.fragmentFrame
import dev.jordond.filmstrip.ffmpeg.support.fragmentOf
import dev.jordond.filmstrip.ffmpeg.support.graySource
import dev.jordond.filmstrip.ffmpeg.support.rampClip
import dev.jordond.filmstrip.ffmpeg.support.slotTime
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.motion.Easing
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class FfmpegKenBurnsMediaTest {
  private val draw = FilterFrames()

  @Test
  fun `a clip with no pan reads its own ramp within the tolerance`() =
    runBlocking<Unit> {
      assertRamp(draw.planesAt(draw.composition(listOf(ramp())), 0), SIZE, NormalizedRect.Full, "no pan")
    }

  @Test
  fun `every easing lands each slot on the region regionAt gives`() =
    runBlocking<Unit> {
      Easing.entries.forEach { easing ->
        val pan = KenBurns(FROM, TO, easing)
        val composition = draw.composition(listOf(ramp(listOf(pan))))
        val frames = MID_SLOTS.map { draw.planesAt(composition, it) }

        MID_SLOTS.zip(frames).forEach { (slot, frame) ->
          assertRamp(frame, SIZE, pan.regionAt(slotTime(slot), SPAN), "$easing slot $slot")
        }
      }
    }

  @Test
  fun `a pan on the second clip follows the composition clock`() =
    runBlocking<Unit> {
      val pan = KenBurns(FROM, TO)
      val composition = draw.composition(listOf(ramp(), ramp(listOf(pan))))
      val slots = MID_SLOTS.map { it + SLOTS_PER_CLIP }
      val frames = slots.map { draw.planesAt(composition, it) }
      val span = TimeRange.of(CLIP_LENGTH, CLIP_LENGTH * 2)

      slots.zip(frames).forEach { (slot, frame) ->
        assertRamp(frame, SIZE, pan.regionAt(slotTime(slot), span), "second clip slot $slot")
      }
    }

  @Test
  fun `a trimmed clip follows the composition clock and not the source`() =
    runBlocking<Unit> {
      val pan = KenBurns(FROM, TO)
      val trimmed = Clip(ramp().source, trim = TimeRange.of(0.5.seconds, 1.5.seconds), effects = listOf(pan))
      val composition = draw.composition(listOf(trimmed))
      val span = TimeRange.of(Duration.ZERO, 1.seconds)
      val slots = listOf(12, 15, 18)
      val frames = slots.map { draw.planesAt(composition, it) }

      slots.zip(frames).forEach { (slot, frame) ->
        assertRamp(frame, SIZE, pan.regionAt(slotTime(slot), span), "trimmed slot $slot")
      }
    }

  @Test
  fun `a luma ramp lands on the analytic code with no bias in the rounding`() {
    val pan = KenBurns(FROM, TO, Easing.Linear)
    val fragment = fragmentOf(BuiltInEffectResolver(), pan, SIZE)
    val span = TimeRange.of(Duration.ZERO, 1.seconds)

    listOf(0.4, 0.5, 0.6).forEach { seconds ->
      val time = seconds.seconds
      val source = "${graySource(SIZE, "$LUMA_BASE+X")},setpts=PTS+$seconds/TB"
      val luma = fragmentFrame(source, SIZE, fragment.chain.render())
      val region = pan.regionAt(time, span)
      val errors =
        (0 until SIZE.width).map { x ->
          val index = (region.left + (x + 0.5) / SIZE.width * region.width) * SIZE.width - 0.5
          luma.luma(x, SIZE.height / 2) - (LUMA_BASE + index)
        }
      withClue("at $seconds mean error ${errors.average()}") { abs(errors.average()) shouldBeLessThanOrEqual MEAN_BIAS }
      errors.forEach { abs(it) shouldBeLessThanOrEqual MAX_STEP }
    }
  }

  @Test
  fun `a pan runs on the frame entering it, before the clip is scaled onto the canvas`() =
    runBlocking<Unit> {
      val big = Size(SIZE.width * 2, SIZE.height * 2)
      val clip = draw.rampClip(big, listOf(KenBurns(FROM, TO)))
      val graph = draw.graphOf(draw.composition(listOf(clip)), ExportSpec(heightPx = SIZE.height))

      val pan = graph.indexOf("geq=")
      val canvas = graph.indexOf("scale=w=${SIZE.width}:h=${SIZE.height}")
      withClue(graph) {
        (pan >= 0 && canvas >= 0) shouldBe true
        (pan < canvas) shouldBe true
      }
    }

  @Test
  fun `a clip at double speed follows the composition clock`() = runBlocking<Unit> { assertSpeed(2.0, 1.seconds) }

  @Test
  fun `a clip at half speed follows the composition clock`() = runBlocking<Unit> { assertSpeed(0.5, 4.seconds) }

  @Test
  fun `a pan inside a contain crop travels over the frame the crop left bars and all`() =
    runBlocking<Unit> {
      val pan = KenBurns(FROM, TO)
      val composition = draw.composition(listOf(ramp(listOf(Crop(AspectRatio.Square, Fit.Contain), pan))))
      val size = outputSize(composition)
      val slots = listOf(24, 30, 36)
      val frames = draw.exportedFrames(composition, slots, PAN_EXPORT_SPEC)
      val bars = (1 - SIZE.height.toDouble() / SIZE.width) / 2

      slots.zip(frames).forEach { (slot, frame) ->
        val region = pan.regionAt(slotTime(slot), SPAN)
        for (y in listOf(4, 22, 45, 68, 86)) {
          val inFrame = region.top + (y + 0.5) / size.height * region.height
          val x = size.width / 2
          val red = frame.channelAt(size.width, x, y, 0)
          val where = "slot $slot row $y read $red, the frame row is $inFrame"
          when {
            inFrame < bars - BAR_MARGIN || inFrame > 1 - bars + BAR_MARGIN -> {
              withClue(where) { red shouldBeLessThanOrEqual BAR_CODE }
            }
            inFrame > bars + BAR_MARGIN && inFrame < 1 - bars - BAR_MARGIN -> {
              val expected = FULL_CODE * (region.left + (x + 0.5) / size.width * region.width)
              withClue("$where, expected $expected") {
                abs(red - expected).roundToInt() shouldBeLessThanOrEqual CONTAIN_TOLERANCE
              }
            }
          }
        }
      }
    }

  private suspend fun assertSpeed(
    speed: Double,
    length: Duration,
  ) {
    val pan = KenBurns(FROM, TO)
    val clip = Clip(ramp().source, effects = listOf(pan), speed = ClipSpeed.Constant(speed))
    val composition = draw.composition(listOf(clip))
    val span = TimeRange.of(Duration.ZERO, length)
    val frames = (length.inWholeMilliseconds * FILTER_RATE / MILLIS).toInt()
    val slots = listOf(0.4, 0.5, 0.6).map { (it * frames).roundToInt() }
    val read = slots.map { draw.planesAt(composition, it) }

    slots.zip(read).forEach { (slot, frame) ->
      assertRamp(frame, SIZE, pan.regionAt(slotTime(slot), span), "speed $speed slot $slot")
    }
  }

  private fun ramp(effects: List<EffectSpec> = emptyList()): Clip = draw.rampClip(SIZE, effects)

  private suspend fun outputSize(composition: Composition): Size =
    draw.engine
      .plan(composition, ExportSpec())
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.size

  private companion object {
    val SIZE = Size(160, 90)
    val FROM = NormalizedRect(0.05f, 0.1f, 0.65f, 0.7f)
    val TO = NormalizedRect(0.4f, 0.3f, 0.95f, 0.85f)
    val CLIP_LENGTH = 2.seconds
    val SPAN = TimeRange.of(Duration.ZERO, CLIP_LENGTH)
    const val SLOTS_PER_CLIP = 2 * FILTER_RATE
    val MID_SLOTS = listOf(24, 30, 36)
    val PROBE_COLUMNS = listOf(12, 40, 80, 120, 148)
    val PROBE_ROWS = listOf(10, 45, 80)
    const val MILLIS = 1000
    const val LUMA_BASE = 20
    const val MEAN_BIAS = 0.15
    const val MAX_STEP = 0.51
    const val CONTAIN_TOLERANCE = 8
    const val BAR_CODE = 24
    const val BAR_MARGIN = 0.03
  }
}

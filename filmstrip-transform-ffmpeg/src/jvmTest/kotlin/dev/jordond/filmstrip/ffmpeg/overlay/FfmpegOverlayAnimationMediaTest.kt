package dev.jordond.filmstrip.ffmpeg.overlay

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.effects.overlay.OverlayFrame
import dev.jordond.filmstrip.effects.overlay.OverlayOffset
import dev.jordond.filmstrip.effects.overlay.drawnRangeWithin
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.effects.overlay.frameAt
import dev.jordond.filmstrip.effects.overlay.frameWithin
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.effects.overlay.slideIn
import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.BLEND_RANGE_FLOOR
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.FRAME
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.RAMP
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_SIZE
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.PROBE_SIDE
import dev.jordond.filmstrip.ffmpeg.support.centreOf
import dev.jordond.filmstrip.ffmpeg.support.drawnAt
import dev.jordond.filmstrip.ffmpeg.support.drawnProbe
import dev.jordond.filmstrip.ffmpeg.support.drawnRect
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.ffmpeg.support.pointIn
import dev.jordond.filmstrip.ffmpeg.support.regionAverage
import dev.jordond.filmstrip.geometry.Corner
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

class FfmpegOverlayAnimationMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `fades a watermark by the ratio the sampler answers`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val solid = fixture.watermark(corner = Corner.BottomEnd)
      val fading = fixture.watermark(corner = Corner.BottomEnd, animation = fade(inDuration = RAMP))
      val bare = fixture.exportedWatermark("filmstrip-overlay-fade-bare", null)
      val opaque = fixture.exportedWatermark("filmstrip-overlay-fade-solid", solid)
      val faded = fixture.exportedWatermark("filmstrip-overlay-fade", fading)
      val size = faded.plan.output.size
      val span = TimeRange.of(Duration.ZERO, faded.plan.duration)
      val probe = centreOf(fading.placedOn(size, OVERLAY_SIZE).rectOn(size), size)

      listOf(RAMP / 4, RAMP * 3 / 4).forEach { at ->
        val expected = fading.frameAt(at, span).shouldNotBeNull().opacity
        val measured =
          blendAlpha(
            regionAverage(bare.file.absolutePath, probe.first, probe.second, PROBE_SIDE, at),
            regionAverage(opaque.file.absolutePath, probe.first, probe.second, PROBE_SIDE, at),
            regionAverage(faded.file.absolutePath, probe.first, probe.second, PROBE_SIDE, at),
          )
        withClue("at $at the file blended at $measured where the sampler answers $expected") {
          (abs(measured - expected) < ALPHA_TOLERANCE).shouldBeTrue()
        }
      }

      val last = faded.plan.duration - FRAME
      withClue("the watermark is gone by $last") { drawnAt(bare, faded, probe, last).shouldBeTrue() }

      listOf(bare, opaque, faded).forEach { it.file.delete() }
    }

  @Test
  fun `slides a watermark to where the shared placement puts it`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val sliding = fixture.watermark(animation = slideIn(OverlayOffset(SLIDE_FRACTION, 0f), RAMP))
      val bare = fixture.exportedWatermark("filmstrip-overlay-slide-bare", null)
      val slid = fixture.exportedWatermark("filmstrip-overlay-slide", sliding)
      val size = slid.plan.output.size
      val span = TimeRange.of(Duration.ZERO, slid.plan.duration)
      val quarter = RAMP / 4
      val threeQuarters = RAMP * 3 / 4
      val early = drawnProbe(sliding, size, span, quarter)
      val late = drawnProbe(sliding, size, span, threeQuarters)

      withClue("the watermark is not where the sampler puts it at $quarter") {
        drawnAt(bare, slid, early, quarter).shouldBeTrue()
      }
      withClue("the watermark is not there at $threeQuarters") {
        drawnAt(bare, slid, late, threeQuarters).shouldBeTrue()
      }
      withClue("the watermark has already arrived at $quarter") { (!drawnAt(bare, slid, late, quarter)).shouldBeTrue() }
      withClue("the watermark has not moved on by $threeQuarters") {
        (!drawnAt(bare, slid, early, threeQuarters)).shouldBeTrue()
      }

      val last = slid.plan.duration - FRAME
      withClue("the watermark is gone by $last") {
        drawnAt(bare, slid, drawnProbe(sliding, size, span, last), last).shouldBeTrue()
      }

      listOf(bare, slid).forEach { it.file.delete() }
    }

  @Test
  fun `moves a watermark animated to an odd pixel onto the even pixel below it`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val bare = fixture.exportedWatermark("filmstrip-overlay-odd-bare", null)
      val size = bare.plan.output.size
      val span = TimeRange.of(Duration.ZERO, bare.plan.duration)
      val authored = drawnRect(fixture.watermark(), size, span, Duration.ZERO).left * size.width
      val target = authored.toInt() + ODD_SHIFT + (authored.toInt() + ODD_SHIFT + 1) % 2
      val shift = OverlayOffset((target - authored) / size.width, 0f)
      val held = fixture.watermark(animation = OverlayAnimation { OverlayFrame(offset = shift) })
      val moved = fixture.exportedWatermark("filmstrip-overlay-odd", held)
      val at = bare.plan.duration / 2
      val rect = drawnRect(held, size, span, at)
      val x = (rect.left * size.width).roundToInt()
      val y = ((rect.top + rect.height / 2) * size.height).roundToInt()

      fun lift(column: Int): Int =
        lumaAt(moved.file.absolutePath, column, y, at) - lumaAt(bare.file.absolutePath, column, y, at)

      withClue("the sampler puts the watermark at x=$x") { (x % 2 == 1).shouldBeTrue() }
      withClue("drawn at x=$x, the column before it lifts by ${lift(x - 1)}") {
        (abs(lift(x - 1)) > EDGE_LIFT).shouldBeTrue()
      }
      withClue("drawn at x=$x, the column two before it lifts by ${lift(x - 2)}") {
        (abs(lift(x - 2)) < EDGE_LIFT).shouldBeTrue()
      }

      listOf(bare, moved).forEach { it.file.delete() }
    }

  @Test
  fun `grows a watermark by the factor the sampler answers`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val growing = fixture.watermark(animation = GROW)
      val bare = fixture.exportedWatermark("filmstrip-overlay-scale-bare", null)
      val grown = fixture.exportedWatermark("filmstrip-overlay-scale", growing)
      val size = grown.plan.output.size
      val span = TimeRange.of(Duration.ZERO, grown.plan.duration)
      val quarter = RAMP / 4
      val threeQuarters = RAMP * 3 / 4
      val early = drawnRect(growing, size, span, quarter)
      val late = drawnRect(growing, size, span, threeQuarters)
      val inside = centreOf(early, size)
      val onlyLate = pointIn((early.right + late.right) / 2, (early.bottom + late.bottom) / 2, size)

      withClue("the watermark is missing at $quarter") { drawnAt(bare, grown, inside, quarter).shouldBeTrue() }
      withClue("the watermark is missing at $threeQuarters") {
        drawnAt(bare, grown, inside, threeQuarters).shouldBeTrue()
      }
      withClue("the watermark has already grown at $quarter") {
        (!drawnAt(bare, grown, onlyLate, quarter)).shouldBeTrue()
      }
      withClue("the watermark has not grown by $threeQuarters") {
        drawnAt(bare, grown, onlyLate, threeQuarters).shouldBeTrue()
      }

      val last = grown.plan.duration - FRAME
      withClue("the watermark is gone by $last") { drawnAt(bare, grown, inside, last).shouldBeTrue() }

      listOf(bare, grown).forEach { it.file.delete() }
    }

  @Test
  fun `grows and fades a watermark by what the sampler answers`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val opaque = fixture.watermark(animation = GROW)
      val growing = fixture.watermark(animation = GROW_AND_FADE)
      val bare = fixture.exportedWatermark("filmstrip-overlay-growfade-bare", null)
      val solid = fixture.exportedWatermark("filmstrip-overlay-growfade-solid", opaque)
      val faded = fixture.exportedWatermark("filmstrip-overlay-growfade", growing)
      val size = faded.plan.output.size
      val span = TimeRange.of(Duration.ZERO, faded.plan.duration)
      val middle = RAMP / 2
      val expected = growing.frameWithin(growing.drawnRangeWithin(span), middle).shouldNotBeNull().opacity
      val opened = drawnRect(growing, size, span, Duration.ZERO)
      val grown = drawnRect(growing, size, span, middle)
      val probes =
        mapOf(
          "the centre" to centreOf(grown, size),
          "the grown band" to pointIn((opened.right + grown.right) / 2, (opened.bottom + grown.bottom) / 2, size),
        )

      probes.forEach { (where, probe) ->
        val measured =
          blendAlpha(
            regionAverage(bare.file.absolutePath, probe.first, probe.second, PROBE_SIDE, middle),
            regionAverage(solid.file.absolutePath, probe.first, probe.second, PROBE_SIDE, middle),
            regionAverage(faded.file.absolutePath, probe.first, probe.second, PROBE_SIDE, middle),
          )
        withClue("at $middle $where blended at $measured where the sampler answers $expected") {
          (abs(measured - expected) < ALPHA_TOLERANCE).shouldBeTrue()
        }
      }

      listOf(bare, solid, faded).forEach { it.file.delete() }
    }

  @Test
  fun `fades a clip's watermark on the clip's own clock`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val fading = fixture.watermark(animation = fade(inDuration = RAMP))
      val bare = fixture.exportedWatermark("filmstrip-overlay-clipfade-bare", null, clips = 2, onClip = true)
      val opaque =
        fixture.exportedWatermark("filmstrip-overlay-clipfade-solid", fixture.watermark(), clips = 2, onClip = true)
      val faded = fixture.exportedWatermark("filmstrip-overlay-clipfade", fading, clips = 2, onClip = true)
      val size = faded.plan.output.size
      val slot = TimeRange.of(faded.plan.duration / 2, faded.plan.duration)
      val probe = centreOf(fading.placedOn(size, OVERLAY_SIZE).rectOn(size), size)

      faded.plan.duration shouldBe 4.seconds
      listOf(slot.start + RAMP / 4, slot.start + RAMP * 3 / 4).forEach { at ->
        val expected = fading.frameAt(at, slot).shouldNotBeNull().opacity
        val measured =
          blendAlpha(
            regionAverage(bare.file.absolutePath, probe.first, probe.second, PROBE_SIDE, at),
            regionAverage(opaque.file.absolutePath, probe.first, probe.second, PROBE_SIDE, at),
            regionAverage(faded.file.absolutePath, probe.first, probe.second, PROBE_SIDE, at),
          )
        withClue("at $at the file blended at $measured where the sampler answers $expected") {
          (abs(measured - expected) < ALPHA_TOLERANCE).shouldBeTrue()
        }
      }

      val last = faded.plan.duration - FRAME
      withClue("the watermark is gone by $last") { drawnAt(bare, faded, probe, last).shouldBeTrue() }

      listOf(bare, opaque, faded).forEach { it.file.delete() }
    }

  private fun blendAlpha(
    bare: Triple<Double, Double, Double>,
    opaque: Triple<Double, Double, Double>,
    blended: Triple<Double, Double, Double>,
  ): Float {
    val under = bare.toList()
    val over = opaque.toList()
    val measured = blended.toList()
    var numerator = 0.0
    var denominator = 0.0
    over.forEachIndexed { channel, value ->
      val range = value - under[channel]
      numerator += (measured[channel] - under[channel]) * range
      denominator += range * range
    }
    withClue("the watermark reads the same as the frame under it") { (denominator > BLEND_RANGE_FLOOR).shouldBeTrue() }

    return (numerator / denominator).toFloat()
  }

  private fun lumaAt(
    path: String,
    x: Int,
    y: Int,
    at: Duration,
  ): Int {
    val process =
      ProcessBuilder(
        hostFfmpeg,
        "-hide_banner",
        "-loglevel",
        "error",
        "-ss",
        formatSeconds(at.toDouble(DurationUnit.SECONDS)),
        "-i",
        path,
        "-vf",
        "format=gray,crop=1:1:$x:$y",
        "-vframes",
        "1",
        "-f",
        "rawvideo",
        "-pix_fmt",
        "gray",
        "-",
      ).start()
    val pixel = process.inputStream.readNBytes(1)
    process.waitFor()
    withClue("ffmpeg read no luma at $x,$y of $path") { pixel.size shouldBe 1 }
    return pixel[0].toInt() and 0xFF
  }

  private companion object {
    const val SLIDE_FRACTION = 0.3f

    val GROW =
      OverlayAnimation { time ->
        OverlayFrame(scale = 1f + (time.elapsed / RAMP).toFloat().coerceIn(0f, 1f))
      }

    val GROW_AND_FADE =
      OverlayAnimation { time ->
        val progress = (time.elapsed / RAMP).toFloat().coerceIn(0f, 1f)
        OverlayFrame(opacity = progress, scale = 1f + progress)
      }

    const val ALPHA_TOLERANCE = 0.1f

    const val EDGE_LIFT = 30

    const val ODD_SHIFT = 20
  }
}

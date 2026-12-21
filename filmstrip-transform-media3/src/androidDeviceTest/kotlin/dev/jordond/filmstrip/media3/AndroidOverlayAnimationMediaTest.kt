package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.effects.overlay.OverlayFrame
import dev.jordond.filmstrip.effects.overlay.OverlayOffset
import dev.jordond.filmstrip.effects.overlay.animatedBy
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.effects.overlay.frameAt
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.effects.overlay.slideIn
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AndroidOverlayAnimationMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aFadedWatermarkIsDrawnAtTheOpacityTheSamplerAnswers() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val still = probe.watermark(Corner.BottomEnd)
      val faded = probe.watermark(Corner.BottomEnd, animation = fade(inDuration = RAMP))

      val plain = probe.export(source, emptyList())
      val opaque = probe.export(source, listOf(still))
      val written = probe.export(source, listOf(faded))

      RAMP_POINTS.forEach { at ->
        val here = probe.frame(written, at)
        val frameSize = here.frameSize()
        val expected = faded.frameAt(at, SPAN)?.opacity ?: error("the watermark is not drawn at $at")
        val measured =
          here.blendedOver(
            probe.frame(plain, at),
            probe.frame(opaque, at),
            still.placedOn(frameSize, BADGE).core(frameSize),
          )

        withClue("at $at the fade measured $measured where the sampler says $expected") {
          (abs(measured - expected) < ALPHA_TOLERANCE) shouldBe true
        }
      }
    }

  @Test
  fun aFadingWatermarkIsDrawnAtTheOpacityTheRunsEndAnswers() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val still = probe.watermark(Corner.BottomEnd)
      val leaving = probe.watermark(Corner.BottomEnd, animation = fade(outDuration = RAMP))

      val plain = probe.export(source, emptyList())
      val opaque = probe.export(source, listOf(still))
      val written = probe.export(source, listOf(leaving))

      RAMP_POINTS.forEach { at ->
        val here = probe.frame(written, at)
        val frameSize = here.frameSize()
        val expected = leaving.frameAt(at, SPAN)?.opacity ?: error("the watermark is not drawn at $at")
        val measured =
          here.blendedOver(
            probe.frame(plain, at),
            probe.frame(opaque, at),
            still.placedOn(frameSize, BADGE).core(frameSize),
          )

        withClue("at $at the fade out measured $measured where the sampler says $expected") {
          (abs(measured - expected) < ALPHA_TOLERANCE) shouldBe true
        }
      }
    }

  @Test
  fun aSlidingWatermarkSitsWhereTheSharedGeometryPutsIt() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val sliding = probe.watermark(Corner.BottomEnd, animation = slideIn(SLIDE_FROM, RAMP))
      val written = probe.export(source, listOf(sliding))

      RAMP_POINTS.forEach { at ->
        val here = probe.frame(written, at)
        val rect = sliding.rectAt(at, here.frameSize())
        val measured = here.badgeCentre(rect.midY) ?: error("no watermark on the row at $at")

        withClue("at $at the watermark sits at $measured where the offset puts it at ${rect.midX}") {
          (abs(measured - rect.midX) < POSITION_TOLERANCE) shouldBe true
        }
      }
    }

  @Test
  fun aGrowingWatermarkIsDrawnAtTheWidthTheSharedGeometryPutsIt() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val growing = probe.watermark(Corner.BottomEnd, animation = GROW)
      val written = probe.export(source, listOf(growing))

      RAMP_POINTS.forEach { at ->
        val here = probe.frame(written, at)
        val rect = growing.rectAt(at, here.frameSize())
        val measured = here.badgeSpan(rect.midY)

        withClue("at $at the watermark spans $measured where the scale makes it ${rect.width}") {
          (abs(measured - rect.width) < SPAN_TOLERANCE) shouldBe true
        }
      }
    }

  @Test
  fun aWatermarkCarriedOffTheFrameStopsAtMedia3sAnchorLimit() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val leaving = probe.watermark(Corner.BottomEnd, animation = slideIn(PAST_THE_EDGE, RAMP))
      val written = probe.export(source, listOf(leaving))

      val here = probe.frame(written, QUARTER)
      val rect = leaving.rectAt(QUARTER, here.frameSize())
      withClue("this offset does not carry the watermark off the frame: $rect") { (rect.right > 1f) shouldBe true }

      val held = 1f - rect.width / 2f
      val measured = here.badgeCentre(rect.midY) ?: error("the watermark left the frame entirely")

      withClue("the clamp left the watermark at $measured where media3's limit puts it at $held") {
        (abs(measured - held) < POSITION_TOLERANCE) shouldBe true
      }
    }

  private fun ImageOverlay.rectAt(
    at: Duration,
    frame: Size,
  ): NormalizedRect {
    val sampled = frameAt(at, SPAN) ?: error("the watermark is not drawn at $at")
    return placedOn(frame, BADGE).animatedBy(sampled).rectOn(frame)
  }

  private companion object {
    val RAMP = 2.seconds
    val SPAN = TimeRange.of(Duration.ZERO, RAMP)
    val QUARTER = 500.milliseconds
    val RAMP_POINTS = listOf(QUARTER, 1_500.milliseconds)

    val SLIDE_FROM = OverlayOffset(-0.4f, 0f)

    val PAST_THE_EDGE = OverlayOffset(0.6f, 0f)

    val GROW = OverlayAnimation { time -> OverlayFrame(scale = 1f + (time.elapsed / RAMP).toFloat().coerceIn(0f, 1f)) }

    const val POSITION_TOLERANCE = 0.05f
  }
}

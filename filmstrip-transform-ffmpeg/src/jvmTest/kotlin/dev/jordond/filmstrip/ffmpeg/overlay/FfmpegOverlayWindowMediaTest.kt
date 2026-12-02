package dev.jordond.filmstrip.ffmpeg.overlay

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.frameAt
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.INSIDE_WINDOW
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.OUTSIDE_WINDOW
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_SIZE
import dev.jordond.filmstrip.ffmpeg.support.centreOf
import dev.jordond.filmstrip.ffmpeg.support.drawnAt
import dev.jordond.filmstrip.ffmpeg.support.frameTime
import dev.jordond.filmstrip.ffmpeg.support.opensOn
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

class FfmpegOverlayWindowMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `shows a clip's window where the composition asked for it`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val windowed = fixture.watermark().let { mark -> ImageOverlay(mark.image, mark.position, visibleDuring = WINDOW) }
      val bare = fixture.exportedWatermark("filmstrip-overlay-window-bare", null, clips = 2, onClip = true)
      val marked = fixture.exportedWatermark("filmstrip-overlay-window", windowed, clips = 2, onClip = true)
      val size = marked.plan.output.size
      val probe = centreOf(windowed.placedOn(size, OVERLAY_SIZE).rectOn(size), size)

      marked.plan.duration shouldBe 4.seconds
      withClue("the watermark is missing inside its window") {
        drawnAt(bare, marked, probe, INSIDE_WINDOW).shouldBeTrue()
      }
      OUTSIDE_WINDOW.forEach { at ->
        withClue("the watermark is drawn at $at, outside its window") {
          (!drawnAt(bare, marked, probe, at)).shouldBeTrue()
        }
      }

      bare.file.delete()
      marked.file.delete()
    }

  @Test
  fun `draws a window to its edges and no further`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val windowed = fixture.watermark().let { mark -> ImageOverlay(mark.image, mark.position, visibleDuring = WINDOW) }
      val bare = fixture.exportedWatermark("filmstrip-overlay-edge-bare", null, clips = 2, onClip = true)
      val marked = fixture.exportedWatermark("filmstrip-overlay-edge", windowed, clips = 2, onClip = true)
      val size = marked.plan.output.size
      val probe = centreOf(windowed.placedOn(size, OVERLAY_SIZE).rectOn(size), size)
      val inside = windowFrames(windowed, marked.plan)

      listOf(inside.first(), inside.last()).forEach { frame ->
        withClue("no watermark on frame $frame") {
          drawnAt(bare, marked, probe, opensOn(frame, marked.plan)).shouldBeTrue()
        }
      }
      listOf(inside.first() - 1, inside.last() + 1).forEach { frame ->
        withClue("a watermark on frame $frame") {
          (!drawnAt(bare, marked, probe, opensOn(frame, marked.plan))).shouldBeTrue()
        }
      }

      bare.file.delete()
      marked.file.delete()
    }

  @Test
  fun `opens a resampled clip's window where the shared sampler puts it`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val windowed =
        fixture.watermark().let { mark -> ImageOverlay(mark.image, mark.position, visibleDuring = RESAMPLED_WINDOW) }
      val resampled = ExportSpec(frameRate = FrameRate.of(RESAMPLED_RATE))
      val bare = fixture.exportedWatermark("filmstrip-overlay-rate-bare", null, onClip = true, spec = resampled)
      val marked = fixture.exportedWatermark("filmstrip-overlay-rate", windowed, onClip = true, spec = resampled)
      val size = marked.plan.output.size
      val probe = centreOf(windowed.placedOn(size, OVERLAY_SIZE).rectOn(size), size)

      marked.plan.output.frameRate shouldBe FrameRate.of(RESAMPLED_RATE)
      val inside = windowFrames(windowed, marked.plan)

      listOf(inside.first() + 1, inside.last() - 1).forEach { frame ->
        withClue("no watermark on frame $frame") {
          drawnAt(bare, marked, probe, opensOn(frame, marked.plan)).shouldBeTrue()
        }
      }
      listOf(inside.first() - 2, inside.last() + 2).forEach { frame ->
        withClue("a watermark on frame $frame") {
          (!drawnAt(bare, marked, probe, opensOn(frame, marked.plan))).shouldBeTrue()
        }
      }

      bare.file.delete()
      marked.file.delete()
    }

  private fun windowFrames(
    spec: ImageOverlay,
    plan: ExportPlan,
  ): List<Int> {
    val rate = plan.output.frameRate
    val span = TimeRange.of(Duration.ZERO, plan.duration)
    val frames = (plan.duration.toDouble(DurationUnit.SECONDS) * rate.toDouble()).toInt()

    return (0 until frames).filter { index -> spec.frameAt(frameTime(index, rate), span) != null }
  }

  private companion object {
    val WINDOW = TimeRange.of(2_500.milliseconds, 3_500.milliseconds)

    const val RESAMPLED_RATE = 24

    val RESAMPLED_WINDOW = TimeRange.of(700.milliseconds, 1_300.milliseconds)
  }
}

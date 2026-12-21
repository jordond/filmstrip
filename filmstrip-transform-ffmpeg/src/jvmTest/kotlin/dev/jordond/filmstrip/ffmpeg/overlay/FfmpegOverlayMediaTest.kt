package dev.jordond.filmstrip.ffmpeg.overlay

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.effects.overlay.OverlayFrame
import dev.jordond.filmstrip.effects.overlay.OverlayOffset
import dev.jordond.filmstrip.effects.overlay.animatedBy
import dev.jordond.filmstrip.effects.overlay.frameAt
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.FRAME
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.RAMP
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.ExportedOverlay
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.BAR_FILL
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_COLOR
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_SIZE
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.PROBE_SIDE
import dev.jordond.filmstrip.ffmpeg.support.WrittenFrame
import dev.jordond.filmstrip.ffmpeg.support.assertReads
import dev.jordond.filmstrip.ffmpeg.support.centreOf
import dev.jordond.filmstrip.ffmpeg.support.channelsOf
import dev.jordond.filmstrip.ffmpeg.support.containedRect
import dev.jordond.filmstrip.ffmpeg.support.drawnAt
import dev.jordond.filmstrip.ffmpeg.support.drawnProbe
import dev.jordond.filmstrip.ffmpeg.support.isNear
import dev.jordond.filmstrip.ffmpeg.support.pngOf
import dev.jordond.filmstrip.ffmpeg.support.pointIn
import dev.jordond.filmstrip.ffmpeg.support.writtenFrames
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.test.AuthoredColors
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration

class FfmpegOverlayMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `draws a watermark across the whole clip`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val bare = fixture.exportedWatermark("filmstrip-overlay-bare", null)
      val marked = fixture.exportedWatermark("filmstrip-overlay-still", fixture.watermark())
      val size = marked.plan.output.size
      val probe = centreOf(fixture.watermark().placedOn(size, OVERLAY_SIZE).rectOn(size), size)

      listOf(Duration.ZERO, marked.plan.duration / 2, marked.plan.duration - FRAME).forEach { at ->
        withClue("the watermark is missing at $at of ${marked.plan.duration}") {
          drawnAt(bare, marked, probe, at).shouldBeTrue()
        }
      }

      bare.file.delete()
      marked.file.delete()
    }

  @Test
  fun `draws a watermark declared on a clip`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val bare = fixture.exportedWatermark("filmstrip-overlay-clip-bare", null, onClip = true)
      val marked = fixture.exportedWatermark("filmstrip-overlay-clip", fixture.watermark(), onClip = true)
      val size = marked.plan.output.size
      val probe = centreOf(fixture.watermark().placedOn(size, OVERLAY_SIZE).rectOn(size), size)

      listOf(Duration.ZERO, marked.plan.duration / 2, marked.plan.duration - FRAME).forEach { at ->
        withClue("the watermark is missing at $at of ${marked.plan.duration}") {
          drawnAt(bare, marked, probe, at).shouldBeTrue()
        }
      }

      bare.file.delete()
      marked.file.delete()
    }

  @Test
  fun `draws an opaque overlay's pixels as their own codes`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      AuthoredColors.COLORS.forEach { color ->
        val overlay = ImageOverlay(ImageSource.ofBytes(pngOf(color.argb, OVERLAY_SIZE)), Corner.TopStart)
        val marked = fixture.exportedOverFill("filmstrip-authored-overlay", overlay)
        val size = marked.plan.output.size
        val probe = centreOf(overlay.placedOn(size, OVERLAY_SIZE).rectOn(size), size)

        assertReads(
          writtenFrames(marked.file.absolutePath, probe = probe),
          channelsOf(color.argb),
          "the overlay in ${channelsOf(color.argb)}",
          drift = AuthoredColors.TOLERANCE.toInt(),
        )

        marked.file.delete()
      }
    }

  @Test
  fun `cuts a clip overlay pushed off its clip at the clip's edge`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val probed =
        fixture.filmstrip
          .probe(
            MediaSource.ofPath(fixture.portrait.absolutePath),
          ).shouldBeInstanceOf<ProbeResult.Success>()
      val source =
        probed.info.video
          .shouldNotBeNull()
          .displaySize
      val image = ImageSource.ofBytes(fixture.watermarkPng(OVERLAY_SIZE))
      val placed = ImageOverlay(image, Corner.TopStart, scale = CLIP_WATERMARK_SCALE).placedOn(source, OVERLAY_SIZE)
      val unmoved = placed.rectOn(source)
      val push = OverlayFrame(offset = OverlayOffset(-(unmoved.left + unmoved.width / 2), 0f))
      val pushed =
        ImageOverlay(image, Corner.TopStart, scale = CLIP_WATERMARK_SCALE, animation = OverlayAnimation { push })
      val rect = placed.animatedBy(push).rectOn(source)
      withClue("the overlay at $rect does not straddle the clip's edge") {
        (rect.left < 0f && rect.right > 0f).shouldBeTrue()
      }

      val bare = exportedLetterbox("filmstrip-overlay-clip-edge-bare", null)
      val marked = exportedLetterbox("filmstrip-overlay-clip-edge", pushed)
      val size = marked.plan.output.size
      val picture = containedRect(source, size)
      val middle = rect.top + rect.height / 2
      val path = marked.file.absolutePath

      assertReads(
        writtenFrames(path, probe = probeOn(picture, rect.right / 2, middle, size)),
        channelsOf(OVERLAY_COLOR),
        "the overlay's half on the clip",
      )
      assertReads(
        writtenFrames(path, probe = probeOn(picture, rect.left / 2, middle, size)),
        channelsOf(BAR_FILL.argb),
        "the bar beside the clip",
      )
      listOf(
        (rect.right + 1f) / 2 to middle,
        rect.right / 2 to (rect.bottom + 1f) / 2,
      ).forEach { (x, y) ->
        val probe = probeOn(picture, x, y, size)
        assertSameFrames(
          writtenFrames(bare.file.absolutePath, probe = probe),
          writtenFrames(path, probe = probe),
          "the clip at $probe",
        )
      }

      bare.file.delete()
      marked.file.delete()
    }

  @Test
  fun `shrinks a wide watermark without aborting the export`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val shrinking = fixture.watermark(animation = VANISH, image = WIDE_WATERMARK)
      val bare = fixture.exportedWatermark("filmstrip-overlay-wide-bare", null)
      val shrunk = fixture.exportedWatermark("filmstrip-overlay-wide", shrinking)
      val size = shrunk.plan.output.size
      val span = TimeRange.of(Duration.ZERO, shrunk.plan.duration)

      val early = RAMP / 8
      withClue("the wide watermark is missing at $early") {
        drawnAt(bare, shrunk, drawnProbe(shrinking, size, span, early, WIDE_WATERMARK), early).shouldBeTrue()
      }
      val last = shrunk.plan.duration - FRAME
      shrinking
        .placedOn(size, WIDE_WATERMARK)
        .animatedBy(shrinking.frameAt(last, span).shouldNotBeNull())
        .size shouldBe Size(1, 1)

      listOf(bare, shrunk).forEach { it.file.delete() }
    }

  private suspend fun exportedLetterbox(
    name: String,
    clipOverlay: ImageOverlay?,
  ): ExportedOverlay {
    val output = File.createTempFile(name, ".mp4").also { it.delete() }
    val composition =
      compositionOf {
        clip(MediaSource.ofPath(fixture.portrait.absolutePath)) {
          clipOverlay?.let { mark -> effects { add(mark) } }
        }
        effects { crop(AspectRatio.Landscape, fit = Fit.Contain) }
        fill(Fill.Solid(BAR_FILL))
      }

    val plan =
      when (val verdict = fixture.filmstrip.plan(composition, ExportSpec())) {
        is Verdict.Capable -> verdict.plan
        is Verdict.Degraded -> verdict.plan
        is Verdict.Incapable -> error(verdict.reasons.joinToString { it.message })
      }
    val finished =
      fixture.filmstrip
        .export(plan, MediaSink.ofPath(output.absolutePath))
        .toList()
        .last()
    if (finished is ExportStatus.Failure) error(finished.error.message)
    finished.shouldBeInstanceOf<ExportStatus.Success>()

    return ExportedOverlay(output, plan)
  }

  private fun probeOn(
    picture: NormalizedRect,
    x: Float,
    y: Float,
    frame: Size,
  ): Pair<Int, Int> =
    pointIn(picture.left + x * picture.width, picture.top + y * picture.height, frame).let { (left, top) ->
      left - PROBE_SIDE / 2 to top - PROBE_SIDE / 2
    }

  private fun assertSameFrames(
    expected: List<WrittenFrame>,
    actual: List<WrittenFrame>,
    what: String,
  ) {
    withClue("no frames read for $what") { expected.isNotEmpty().shouldBeTrue() }
    withClue("$what read ${actual.size} frames, expected ${expected.size}") {
      (expected.size == actual.size).shouldBeTrue()
    }
    expected.zip(actual).forEachIndexed { index, (want, got) ->
      val wanted = Triple(want.red, want.green, want.blue)
      val read = Triple(got.red, got.green, got.blue)
      withClue("$what read $read on frame $index, expected $wanted") { read.isNear(wanted).shouldBeTrue() }
    }
  }

  private companion object {
    const val CLIP_WATERMARK_SCALE = 0.4f

    val VANISH = OverlayAnimation { time -> OverlayFrame(scale = 1f - (time.elapsed / (RAMP / 2)).toFloat()) }

    val WIDE_WATERMARK = Size(200, 50)
  }
}

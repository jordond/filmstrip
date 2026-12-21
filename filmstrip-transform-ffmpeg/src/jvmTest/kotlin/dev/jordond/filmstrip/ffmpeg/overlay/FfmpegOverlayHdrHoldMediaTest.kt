package dev.jordond.filmstrip.ffmpeg.overlay

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.frameAt
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.CODE_TOLERANCE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.COLOR_READ_HDR_SPEC
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.HALF
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.ExportedOverlay
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_SIZE
import dev.jordond.filmstrip.ffmpeg.support.centreOf
import dev.jordond.filmstrip.ffmpeg.support.containedRect
import dev.jordond.filmstrip.ffmpeg.support.drawnRect
import dev.jordond.filmstrip.ffmpeg.support.frameTime
import dev.jordond.filmstrip.ffmpeg.support.opensOn
import dev.jordond.filmstrip.ffmpeg.support.pngOf
import dev.jordond.filmstrip.ffmpeg.support.pointIn
import dev.jordond.filmstrip.ffmpeg.support.tenBitCodesAt
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.AuthoredColors.MID_GREEN
import dev.jordond.filmstrip.test.AuthoredColors.MID_GREY
import dev.jordond.filmstrip.test.HdrOverlayCells.BLACK
import dev.jordond.filmstrip.test.HdrOverlayCells.WHITE
import dev.jordond.filmstrip.test.OverlayPixels.hdrSourceOver
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

class FfmpegOverlayHdrHoldMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `a still overlay on a kept PQ grade is drawn on every frame of a two clip export`() =
    runTest(timeout = TIMEOUT) { assertHeld(HdrTransfer.Pq) }

  @Test
  fun `a still overlay on a kept HLG grade is drawn on every frame of a two clip export`() =
    runTest(timeout = TIMEOUT) { assertHeld(HdrTransfer.Hlg) }

  @Test
  fun `a windowed overlay on a kept PQ grade is drawn inside its window and nowhere else`() =
    runTest(timeout = TIMEOUT) { assertWindowed(HdrTransfer.Pq) }

  @Test
  fun `a windowed overlay on a kept HLG grade is drawn inside its window and nowhere else`() =
    runTest(timeout = TIMEOUT) { assertWindowed(HdrTransfer.Hlg) }

  private suspend fun assertHeld(transfer: HdrTransfer) {
    val onClip = overlay(MID_GREEN.argb)
    val onBar = listOf(overlay(MID_GREY.argb), overlay(WHITE.argb, HALF))
    val exported = exported(transfer, onBar, clips = 2, onLastClip = onClip)
    val plan = exported.plan
    val rate = plan.output.frameRate
    val frames = framesIn(plan.duration, rate)
    val clipFrames = framesIn(CLIP_LENGTH, rate)
    plan.duration shouldBe CLIP_LENGTH * 2

    val bar = barProbe(plan)
    val blended = expectedCodes(transfer, MID_GREY, WHITE, HALF)
    for (index in listOf(0, frames / 2, frames - 1)) {
      val read = tenBitCodesAt(exported.file, bar, opensOn(index, plan))
      assertCodes(read, blended, "$transfer composition overlay on frame $index of $frames")
    }

    val clip = clipProbe(onClip, plan)
    val opaque = expectedCodes(transfer, MID_GREY, MID_GREEN, 1f)
    for (index in listOf(clipFrames, clipFrames + (frames - clipFrames) / 2, frames - 1)) {
      val read = tenBitCodesAt(exported.file, clip, opensOn(index, plan))
      assertCodes(read, opaque, "$transfer clip overlay on frame $index of $frames")
    }
    val bare = exported(transfer, onBar, clips = 2)
    val firstClip = opensOn(clipFrames / 2, plan)
    val picture = tenBitCodesAt(bare.file, clip, firstClip)
    withClue(
      "$transfer first clip's picture read ${picture.toList()}, too close to the overlay's ${opaque.toList()} to " +
        "tell it from one drawn there",
    ) { picture.indices.any { abs(picture[it] - opaque[it]) > 2 * CODE_TOLERANCE }.shouldBeTrue() }
    assertCodes(tenBitCodesAt(exported.file, clip, firstClip), picture, "$transfer first clip under the clip's overlay")

    listOf(exported, bare).forEach { it.file.delete() }
  }

  private suspend fun assertWindowed(transfer: HdrTransfer) {
    val windowed =
      ImageOverlay(
        image = ImageSource.ofBytes(pngOf(WHITE.argb, OVERLAY_SIZE)),
        corner = Corner.TopStart,
        opacity = HALF,
        visibleDuring = WINDOW,
      )
    val exported = exported(transfer, listOf(overlay(MID_GREY.argb), windowed))
    val plan = exported.plan
    val rate = plan.output.frameRate
    val frames = framesIn(plan.duration, rate)
    val span = TimeRange.of(Duration.ZERO, plan.duration)
    val inside = (0 until frames).filter { windowed.frameAt(frameTime(it, rate), span) != null }
    withClue("the window $inside reaches an end of the export") {
      (inside.first() > 1 && inside.last() < frames - 2).shouldBeTrue()
    }

    val probe = barProbe(plan)
    val drawn = expectedCodes(transfer, MID_GREY, WHITE, HALF)
    val bare = expectedCodes(transfer, MID_GREY, MID_GREY, 1f)
    for (index in listOf(inside.first(), inside[inside.size / 2], inside.last())) {
      val read = tenBitCodesAt(exported.file, probe, opensOn(index, plan))
      assertCodes(read, drawn, "$transfer inside, frame $index")
    }
    for (index in listOf(0, inside.first() - 1, inside.last() + 1, frames - 1)) {
      assertCodes(tenBitCodesAt(exported.file, probe, opensOn(index, plan)), bare, "$transfer outside, frame $index")
    }

    exported.file.delete()
  }

  private fun expectedCodes(
    transfer: HdrTransfer,
    background: ArgbColor,
    color: ArgbColor,
    alpha: Float,
  ): IntArray = tenBitCodesFromSignal(transfer.signalFromNits(hdrSourceOver(authoredHdrNits(background), color, alpha)))

  private fun assertCodes(
    read: IntArray,
    expected: IntArray,
    what: String,
  ) {
    withClue("$what read ${read.toList()}, expected ${expected.toList()}") {
      read.indices.all { abs(read[it] - expected[it]) <= CODE_TOLERANCE }.shouldBeTrue()
    }
  }

  private fun framesIn(
    length: Duration,
    rate: FrameRate,
  ): Int = (length.toDouble(DurationUnit.SECONDS) * rate.toDouble()).roundToInt()

  private fun overlay(
    color: Int,
    opacity: Float = 1f,
  ): ImageOverlay = ImageOverlay(ImageSource.ofBytes(pngOf(color, OVERLAY_SIZE)), Corner.TopStart, opacity = opacity)

  private fun barProbe(plan: ExportPlan): Pair<Int, Int> {
    val size = plan.output.size
    val rect = drawnRect(overlay(WHITE.argb), size, TimeRange.of(Duration.ZERO, plan.duration), Duration.ZERO)
    val content = containedRect(FIXTURE_SIZE, size)
    withClue("the overlay at $rect is not inside the bar above $content") { (rect.bottom < content.top).shouldBeTrue() }
    return centreOf(rect, size)
  }

  private fun clipProbe(
    spec: ImageOverlay,
    plan: ExportPlan,
  ): Pair<Int, Int> {
    val rect = drawnRect(spec, FIXTURE_SIZE, TimeRange.of(Duration.ZERO, CLIP_LENGTH), Duration.ZERO)
    val content = containedRect(FIXTURE_SIZE, plan.output.size)
    return pointIn(
      content.left + (rect.left + rect.width / 2) * content.width,
      content.top + (rect.top + rect.height / 2) * content.height,
      plan.output.size,
    )
  }

  private suspend fun exported(
    transfer: HdrTransfer,
    overlays: List<ImageOverlay>,
    clips: Int = 1,
    onLastClip: ImageOverlay? = null,
  ): ExportedOverlay {
    val source = if (transfer == HdrTransfer.Pq) fixture.hdr else fixture.hdrHlg
    val output = File.createTempFile("filmstrip-hdr-overlay-hold", ".mp4").also { it.delete() }
    val composition =
      compositionOf {
        track {
          repeat(clips) { index ->
            clip(MediaSource.ofPath(source.absolutePath)) {
              if (index == clips - 1) onLastClip?.let { mark -> effects { add(mark) } }
            }
          }
        }
        effects {
          crop(AspectRatio.Portrait, fit = Fit.Contain)
          overlays.forEach { add(it) }
        }
        fill(Fill.Solid(BLACK))
      }
    val plan =
      when (val verdict = fixture.filmstrip.plan(composition, COLOR_READ_HDR_SPEC)) {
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

  private companion object {
    val FIXTURE_SIZE = Size(1280, 720)
    val CLIP_LENGTH = 2.seconds

    val WINDOW = TimeRange.of(510.milliseconds, 1_490.milliseconds)
  }
}

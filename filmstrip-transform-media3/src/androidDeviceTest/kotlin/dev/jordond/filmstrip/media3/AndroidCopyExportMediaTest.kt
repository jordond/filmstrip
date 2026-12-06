package dev.jordond.filmstrip.media3

import android.os.Build
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.ForcedExportRoute
import dev.jordond.filmstrip.media3.internal.route.FRAME_PROCESSOR_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.AssumptionViolatedException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AndroidCopyExportMediaTest : AndroidExportCase() {
  @AfterTest
  fun releaseTheRoute() {
    ForcedExportRoute.route = null
  }

  @Test
  fun carriesTheSourceRotationIntoTheOutputContainerWhenItReEncodes() =
    runTest(timeout = TIMEOUT) {
      ForcedExportRoute.route = Media3Route.Single
      val source = rotatedFixture()
      val probed = probe.infoOf(source)
      val rotation = probed.video.shouldNotBeNull().rotationDegrees

      val written = export(probe.plan(composition(source), ExportSpec(heightPx = 240))).video.shouldNotBeNull()

      withClue("coded ${written.codedSize}, display ${written.displaySize}") {
        written.rotationDegrees shouldBe rotation
      }
      withClue("expected the frames left landscape, got ${written.codedSize}") {
        (written.codedSize.width > written.codedSize.height) shouldBe true
      }
    }

  @Test
  fun carriesTheSourceRotationIntoTheOutputContainerWhenItCopies() =
    runTest(timeout = TIMEOUT) {
      val source = rotatedFixture()
      val probed = probe.infoOf(source)
      val rotation = probed.video.shouldNotBeNull().rotationDegrees
      val plan = probe.plan(composition(source), ExportSpec())
      withClue("this export was meant to copy the streams across") { plan.path shouldBe ExportPath.Copy }

      val written = export(plan).video.shouldNotBeNull()

      withClue("coded ${written.codedSize}, display ${written.displaySize}") {
        written.rotationDegrees shouldBe rotation
      }
    }

  @Test
  fun aSnappedTrimCopiesTheWindowRatherThanReEncodingIt() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(CLIP_LONG)
      val trimmed =
        composition(Clip(source, trim = TimeRange.of(TRIM_START, TRIM_END), snapWithin = SNAP_WITHIN))

      val plan = probe.plan(trimmed, ExportSpec())
      withClue("a snapped trim on an untouched clip is meant to copy") { plan.path shouldBe ExportPath.Copy }
      val clip =
        lowered(trimmed, ExportSpec())
          .tracks
          .first()
          .clips
          .single()
      withClue("the copy has no decoder to walk to the cut with") { clip.startsAtKeyFrame shouldBe true }

      val written = export(plan)

      withClue("the copy wrote ${written.duration} for a window of ${clip.outputDuration}") {
        (written.duration >= clip.outputDuration - DURATION_TOLERANCE) shouldBe true
      }
      withClue("the copy wrote ${written.duration}, which is the whole ${clip.info.duration} source") {
        (written.duration < clip.info.duration - DURATION_TOLERANCE) shouldBe true
      }
    }

  @Test
  fun aTrimBeyondItsSnapToleranceTranscodesAndReportsTheBlocker() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(CLIP_LONG)
      val trimmed =
        composition(Clip(source, trim = TimeRange.of(TRIM_START, TRIM_END), snapWithin = TOO_NARROW_TO_SNAP))

      val plan = probe.plan(trimmed, ExportSpec())

      withClue("a cut the tolerance cannot reach has to decode to it") { plan.path shouldBe ExportPath.Transcode }
      withClue("the caller was not told why the copy was skipped: ${plan.copyBlockedBy}") {
        (CopyBlocker.TrimNotOnSyncSample in plan.copyBlockedBy) shouldBe true
      }
    }

  @Test
  fun writesARotateEffectToTheContainerRatherThanTheFrames() =
    runTest(timeout = TIMEOUT) {
      ForcedExportRoute.route = Media3Route.Single
      val source = probe.fixture(CLIP)
      val turned = composition(Clip(source, effects = listOf(Rotate(degrees = 90))))

      val written = export(probe.plan(turned, ExportSpec())).video.shouldNotBeNull()

      withClue("the turn reached neither the frames nor the container") { (written.rotationDegrees != 0) shouldBe true }
      withClue("expected the frames left landscape, got ${written.codedSize}") {
        (written.codedSize.width > written.codedSize.height) shouldBe true
      }
      withClue("expected a portrait display, got ${written.displaySize}") {
        (written.displaySize.height > written.displaySize.width) shouldBe true
      }
    }

  @Test
  fun theFrameProcessorRouteTurnsTheFramesOfARotatedSourceItReEncodes() =
    runTest(timeout = TIMEOUT) {
      needsTheFrameProcessorRoute()
      ForcedExportRoute.route = Media3Route.TwoInput
      val source = rotatedFixture()

      val written = export(probe.plan(composition(source), ExportSpec(heightPx = 240))).video.shouldNotBeNull()

      withClue("media3 left the turn in the container, coded ${written.codedSize}") {
        written.rotationDegrees shouldBe 0
      }
      withClue("expected a portrait display, got ${written.displaySize}") {
        (written.displaySize.height > written.displaySize.width) shouldBe true
      }
    }

  @Test
  fun theFrameProcessorRouteDrawsARotateEffectIntoTheFrames() =
    runTest(timeout = TIMEOUT) {
      needsTheFrameProcessorRoute()
      ForcedExportRoute.route = Media3Route.TwoInput
      val turned = composition(Clip(probe.fixture(CLIP), effects = listOf(Rotate(degrees = 90))))

      val written = export(probe.plan(turned, ExportSpec())).video.shouldNotBeNull()

      withClue("media3 left the turn in the container, coded ${written.codedSize}") {
        written.rotationDegrees shouldBe 0
      }
      withClue("expected a portrait display, got ${written.displaySize}") {
        (written.displaySize.height > written.displaySize.width) shouldBe true
      }
    }

  private fun needsTheFrameProcessorRoute() {
    if (Build.VERSION.SDK_INT < FRAME_PROCESSOR_MIN_SDK) {
      throw AssumptionViolatedException("the frame processor route runs from API $FRAME_PROCESSOR_MIN_SDK")
    }
  }

  private suspend fun rotatedFixture(): MediaSource {
    val source = probe.fixture(CLIP_ROTATED)
    val video = probe.infoOf(source).video.shouldNotBeNull()

    withClue("the fixture arrived without its rotation") { (video.rotationDegrees != 0) shouldBe true }
    withClue("the fixture's frames are not landscape") {
      (video.codedSize.width > video.codedSize.height) shouldBe true
    }
    withClue("the fixture does not display portrait") {
      (video.displaySize.height > video.displaySize.width) shouldBe true
    }
    return source
  }

  private companion object {
    val TRIM_START = 4_500.milliseconds
    val TRIM_END = 7_250.milliseconds

    val SNAP_WITHIN = 1.seconds

    val TOO_NARROW_TO_SNAP = 100.milliseconds
  }
}

package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Exports that can skip the encoder: the source rotation carried into the container, and a trim that copies
 * its window or reports what made it transcode.
 */
class AndroidCopyExportMediaTest : AndroidExportCase() {
  @Test
  fun carriesTheSourceRotationIntoTheOutputContainerWhenItReEncodes() =
    runTest(timeout = TIMEOUT) {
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

  // A trim used to force a re-encode on every backend. A snap tolerance wide enough to reach the
  // sync sample at or before the cut is what leaves an otherwise untouched clip on the copy path,
  // so the claim is both that the path is a copy and that the window survives it.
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

      // The cut may open earlier than asked, since a copy has to begin on a sync sample, so the
      // written run is the window at least and the window plus the group it opened in at most.
      withClue("the copy wrote ${written.duration} for a window of ${clip.outputDuration}") {
        (written.duration >= clip.outputDuration - DURATION_TOLERANCE) shouldBe true
      }
      withClue("the copy wrote ${written.duration}, which is the whole ${clip.info.duration} source") {
        (written.duration < clip.info.duration - DURATION_TOLERANCE) shouldBe true
      }
    }

  // A tolerance too narrow to reach a sync sample leaves nothing for the copy to open on, so this
  // trim decodes to its cut like any other, and the plan is left to say why rather than an
  // adjustment nobody asked to be told about.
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
      val source = probe.fixture(CLIP)
      val turned = composition(Clip(source, effects = listOf(Rotate(degrees = 90))))

      val written = export(probe.plan(turned, ExportSpec())).video.shouldNotBeNull()

      // The quarter turn has to land somewhere, and it is not in the frames: they come back the
      // landscape size they went in at, with the container carrying the turn.
      withClue("the turn reached neither the frames nor the container") { (written.rotationDegrees != 0) shouldBe true }
      withClue("expected the frames left landscape, got ${written.codedSize}") {
        (written.codedSize.width > written.codedSize.height) shouldBe true
      }
      withClue("expected a portrait display, got ${written.displaySize}") {
        (written.displaySize.height > written.displaySize.width) shouldBe true
      }
    }

  /**
   * The rotated clip, checked to still carry its quarter turn before anything is asked of it.
   *
   * A fixture that lost its rotation somewhere between ffmpeg and the device would make the
   * rotation tests pass by describing a clip that was never rotated.
   */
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
    // A window inside CLIP_LONG's twelve seconds, opening between two of its sync samples rather
    // than on one, since a cut that already sits on a key frame snaps nowhere and would pass
    // whether the snap works or not. CLIP_LONG is encoded with a key frame every second, so this
    // cut sits half a second past the sync sample it snaps back to.
    val TRIM_START = 4_500.milliseconds
    val TRIM_END = 7_250.milliseconds

    // Comfortably past the half second gap TRIM_START leaves to reach a sync sample.
    val SNAP_WITHIN = 1.seconds

    // Comfortably short of that same gap, so the cut is never mistaken for one the snap reaches.
    val TOO_NARROW_TO_SNAP = 100.milliseconds
  }
}

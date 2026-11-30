package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.transform.internal.copy.CopyPacket
import dev.jordond.filmstrip.transform.internal.copy.NONE_ON_GRID_COPY
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/**
 * Plans that may skip the encoder: when an untouched clip copies, and where a snapped cut lands when it does
 * or does not.
 */
class PlannerCopyTest : PlannerCase() {
  // What the engine hands the planner once ffprobe has named the sync sample ahead of the cut.
  private val openings = mapOf(landscape to SYNC_SAMPLE)

  // Every export here writes mp4, and mp4 has no sample entry for VP8, so an otherwise untouched
  // clip that carries one has to be encoded rather than copied. The muxer would refuse a copy that
  // reached it, and the plan would have promised one.
  @Test
  fun `an untouched clip mp4 cannot carry is encoded rather than copied`() {
    val source = MediaSource.of("/clips/untouched-vp8.webm")
    val composition = Composition(listOf(Track(listOf(Clip(source)))))
    val infos = mapOf(source to info(Size(1920, 1080), 6_000.milliseconds, codec = "vp8"))

    val verdict = planner().lower(composition, Ask(ExportSpec(), device(), infos)).verdict

    verdict.shouldBeInstanceOf<Verdict.Capable>().plan.path shouldBe ExportPath.Transcode
  }

  // The cheapest fix for HDR on a build with no tone curve: an untouched clip needs no filter graph at
  // all, so a copy keeps the grade exactly whatever the build can do.
  @Test
  fun `an untouched graded source copies on a build that cannot tone map`() {
    val composition = Composition(listOf(Track(listOf(Clip(graded)))))

    val verdict = planner().lower(composition, Ask(ExportSpec(), device(), infos)).verdict

    verdict.shouldBeInstanceOf<Verdict.Capable>().plan.path shouldBe ExportPath.Copy
  }

  // A trim used to force a re-encode on every backend. A snapWithin wide enough to reach the sync
  // sample before the cut leaves an otherwise untouched clip on the copy path, and the window has
  // to reach the input's own bounds since a copy runs no graph to carry it.
  @Test
  fun `a reachable snap on an untouched clip copies the window rather than re-encoding it`() {
    val composition = trimmed(snapWithin = SNAP_WITHIN)

    val lowering = planner().lower(composition, Ask(ExportSpec(), device(), infos, openings))

    lowering.verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.path shouldBe ExportPath.Copy
    val clip =
      lowering.export.composition!!
        .tracks
        .single()
        .clips
        .single()
    clip.startsAtKeyFrame shouldBe true
    // The planner already moved the cut back, so the input lays that window and derives nothing of
    // its own.
    clip.start shouldBe SYNC_SAMPLE
    val input = lowering.graph!!.inputs.single()
    input.startSeconds shouldBe clip.start.toDouble(DurationUnit.SECONDS)
    input.durationSeconds shouldBe clip.sourceDuration.toDouble(DurationUnit.SECONDS)
  }

  // Snapping only saves the work it costs accuracy for on a copy. An export with an effect on it
  // decodes the leading group of pictures anyway, so the cut lands where it was asked and the
  // caller is told which term cost them the copy.
  @Test
  fun `a snapped clip with an effect transcodes from the cut it asked for`() {
    val composition =
      Composition(
        listOf(
          Track(
            listOf(
              Clip(
                source = landscape,
                trim = TimeRange.of(TRIM_START, TRIM_END),
                effects = listOf(Rotate(180)),
                snapWithin = SNAP_WITHIN,
              ),
            ),
          ),
        ),
      )

    val lowering = planner().lower(composition, Ask(ExportSpec(), device(), infos, openings))

    val verdict = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    verdict.plan.path shouldBe ExportPath.Transcode
    verdict.plan.copyBlockedBy shouldContain CopyBlocker.ClipHasEffects
    val clip =
      lowering.export.composition!!
        .tracks
        .single()
        .clips
        .single()
    clip.startsAtKeyFrame shouldBe false
    clip.start shouldBe TRIM_START
  }

  // Every packet has a time and none lands on the grid, so the count is zero and the copy would write no video.
  @Test
  fun `a copy no packet lands on the grid of is refused by name`() {
    val composition = trimmed(snapWithin = SNAP_WITHIN)
    val pastTheGrid = (0 until 30).map { CopyPacket(TRIM_END + it.seconds / 30, key = it == 0) }

    val lowering =
      planner().lower(composition, Ask(ExportSpec(), device(), infos, openings, copyPackets = pastTheGrid))

    val verdict = lowering.verdict.shouldBeInstanceOf<Verdict.Incapable>()
    verdict.reasons.single() shouldBe FilmstripError.SourceUnreadable(landscape.describe(), NONE_ON_GRID_COPY)
    lowering.graph shouldBe null
  }

  // Zero is the default, and it means the cut lands where it was asked, which no stream copy can
  // promise on a cut that is not already a sync sample. The trim therefore goes on re-encoding and
  // the plan names the term that cost it the copy.
  @Test
  fun `a cut left at the default snap does not move and does not copy`() {
    val composition = trimmed()

    val lowering = planner().lower(composition, Ask(ExportSpec(), device(), infos, openings))

    val verdict = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    verdict.plan.path shouldBe ExportPath.Transcode
    verdict.plan.copyBlockedBy shouldContain CopyBlocker.TrimNotOnSyncSample
    lowering.export.composition!!
      .tracks
      .single()
      .clips
      .single()
      .start shouldBe TRIM_START
  }

  // The snap is a bound, not a licence to move as far as the nearest sync sample happens to sit.
  @Test
  fun `a snap too narrow to reach the sync sample leaves the cut where it was asked`() {
    val composition = trimmed(snapWithin = TRIM_START - SYNC_SAMPLE - 1.milliseconds)

    val lowering = planner().lower(composition, Ask(ExportSpec(), device(), infos, openings))

    val verdict = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    verdict.plan.path shouldBe ExportPath.Transcode
    verdict.plan.copyBlockedBy shouldContain CopyBlocker.TrimNotOnSyncSample
  }

  private fun trimmed(snapWithin: Duration = Duration.ZERO): Composition =
    Composition(
      listOf(Track(listOf(Clip(landscape, trim = TimeRange.of(TRIM_START, TRIM_END), snapWithin = snapWithin)))),
    )

  private companion object {
    // A window inside the landscape source's four seconds, clear of both ends and of the middle, so a
    // lowering that dropped one bound cannot land on the same answer by accident.
    val TRIM_START = 1_200.milliseconds
    val TRIM_END = 2_800.milliseconds

    // Where a copy of the landscape source could open for that cut, standing in for what the engine's
    // own ffprobe reads. Behind the cut rather than on it, so a snap either moves or is refused and
    // neither reading passes for the other.
    val SYNC_SAMPLE = 1_000.milliseconds

    // Wide enough to reach SYNC_SAMPLE with room to spare, so the test pins the reachable case rather
    // than the boundary one.
    val SNAP_WITHIN = 500.milliseconds
  }
}

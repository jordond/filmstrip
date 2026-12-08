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

class PlannerCopyTest : PlannerCase() {
  private val openings = mapOf(landscape to SYNC_SAMPLE)

  @Test
  fun `an untouched clip mp4 cannot carry is encoded rather than copied`() {
    val source = MediaSource.ofPath("/clips/untouched-vp8.webm")
    val composition = Composition(listOf(Track(listOf(Clip(source)))))
    val infos = mapOf(source to info(Size(1920, 1080), 6_000.milliseconds, codec = "vp8"))

    val verdict = planner().lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap())).verdict

    verdict.shouldBeInstanceOf<Verdict.Capable>().plan.path shouldBe ExportPath.Transcode
  }

  @Test
  fun `an untouched graded source copies on a build that cannot tone map`() {
    val composition = Composition(listOf(Track(listOf(Clip(graded)))))

    val verdict = planner().lower(composition, Ask(ExportSpec(), device(), infos, undecodable = emptyMap())).verdict

    verdict.shouldBeInstanceOf<Verdict.Capable>().plan.path shouldBe ExportPath.Copy
  }

  @Test
  fun `a reachable snap on an untouched clip copies the window rather than re-encoding it`() {
    val composition = trimmed(snapWithin = SNAP_WITHIN)

    val lowering = planner().lower(composition, Ask(ExportSpec(), device(), infos, openings, undecodable = emptyMap()))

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
    clip.start shouldBe SYNC_SAMPLE
    val input = lowering.graph!!.inputs.single()
    input.startSeconds shouldBe clip.start.toDouble(DurationUnit.SECONDS)
    input.durationSeconds shouldBe clip.sourceDuration.toDouble(DurationUnit.SECONDS)
  }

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

    val lowering = planner().lower(composition, Ask(ExportSpec(), device(), infos, openings, undecodable = emptyMap()))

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

  @Test
  fun `a copy no packet lands on the grid of is refused by name`() {
    val composition = trimmed(snapWithin = SNAP_WITHIN)
    val pastTheGrid = (0 until 30).map { CopyPacket(TRIM_END + it.seconds / 30, key = it == 0) }

    val lowering =
      planner().lower(
        composition,
        Ask(ExportSpec(), device(), infos, openings, copyPackets = pastTheGrid, undecodable = emptyMap()),
      )

    val verdict = lowering.verdict.shouldBeInstanceOf<Verdict.Incapable>()
    verdict.reasons.single() shouldBe FilmstripError.SourceUnreadable(landscape.describe(), NONE_ON_GRID_COPY)
    lowering.graph shouldBe null
  }

  @Test
  fun `a cut left at the default snap does not move and does not copy`() {
    val composition = trimmed()

    val lowering = planner().lower(composition, Ask(ExportSpec(), device(), infos, openings, undecodable = emptyMap()))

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

  @Test
  fun `a snap too narrow to reach the sync sample leaves the cut where it was asked`() {
    val composition = trimmed(snapWithin = TRIM_START - SYNC_SAMPLE - 1.milliseconds)

    val lowering = planner().lower(composition, Ask(ExportSpec(), device(), infos, openings, undecodable = emptyMap()))

    val verdict = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    verdict.plan.path shouldBe ExportPath.Transcode
    verdict.plan.copyBlockedBy shouldContain CopyBlocker.TrimNotOnSyncSample
  }

  private fun trimmed(snapWithin: Duration = Duration.ZERO): Composition =
    Composition(
      listOf(Track(listOf(Clip(landscape, trim = TimeRange.of(TRIM_START, TRIM_END), snapWithin = snapWithin)))),
    )

  private companion object {
    val TRIM_START = 1_200.milliseconds
    val TRIM_END = 2_800.milliseconds

    val SYNC_SAMPLE = 1_000.milliseconds

    val SNAP_WITHIN = 500.milliseconds
  }
}

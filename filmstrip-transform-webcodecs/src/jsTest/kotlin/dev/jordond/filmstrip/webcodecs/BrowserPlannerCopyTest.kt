package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.trackCodecOf
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

/**
 * When the browser planner copies packets and when it transcodes.
 *
 * Covers untouched sources per codec, snapped openings and what blocks a copy.
 */
class BrowserPlannerCopyTest : BrowserPlannerCase() {
  // A trim used to force the encode path. A clip that lets the cut move back far enough to reach a
  // sync sample stays on mediabunny's packet copy, and the window it copies opens on that sample
  // rather than on the cut. The tolerance is taken between the two, since a copy that ignored it
  // and one that always honoured it agree at either end.
  @Test
  fun aReachableOpeningCopiesFromTheSyncSampleRatherThanTheCut() {
    val clip = Clip(source("a"), trim = TimeRange(TRIM_START, TRIM_END), snapWithin = REACHES)
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)

    val lowering = lower(composition, ExportSpec(), openings = mapOf(clip.source to OPENING))

    val plan = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.path shouldBe ExportPath.Copy
    withClue("the copy was blocked by ${plan.copyBlockedBy}") { plan.copyBlockedBy.isEmpty() shouldBe true }
    val render = lowering.graph.shouldNotBeNull()
    render.duration shouldBe TRIM_END - OPENING
    val rendered = render.clips.single()
    rendered.trimStartUs shouldBe OPENING.inWholeMicroseconds.toDouble()
    rendered.trimEndUs shouldBe TRIM_END.inWholeMicroseconds.toDouble()
  }

  // The same opening, with a tolerance that does not reach it. The cut stays where it was asked
  // for and the plan names the trim as what cost the copy.
  @Test
  fun anOpeningOutOfReachBlocksTheCopyAndLeavesTheCutAlone() {
    val clip = Clip(source("a"), trim = TimeRange(TRIM_START, TRIM_END), snapWithin = FALLS_SHORT)
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)

    val lowering = lower(composition, ExportSpec(), openings = mapOf(clip.source to OPENING))

    val plan = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.path shouldBe ExportPath.Transcode
    withClue("the plan blamed ${plan.copyBlockedBy}") {
      (CopyBlocker.TrimNotOnSyncSample in plan.copyBlockedBy) shouldBe true
    }
    val render = lowering.graph.shouldNotBeNull()
    render.duration shouldBe TRIM_END - TRIM_START
    render.clips.single().trimStartUs shouldBe TRIM_START.inWholeMicroseconds.toDouble()
  }

  // Zero is the default, and it says the cut lands where it was asked for however close a sync
  // sample sits to it.
  @Test
  fun aTrimLeftAtTheDefaultToleranceBlocksTheCopy() {
    val clip = Clip(source("a"), trim = TimeRange(TRIM_START, TRIM_END))
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)

    val lowering = lower(composition, ExportSpec(), openings = mapOf(clip.source to OPENING))

    val plan = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.path shouldBe ExportPath.Transcode
    withClue("the plan blamed ${plan.copyBlockedBy}") {
      (CopyBlocker.TrimNotOnSyncSample in plan.copyBlockedBy) shouldBe true
    }
    lowering.graph
      .shouldNotBeNull()
      .clips
      .single()
      .trimStartUs shouldBe TRIM_START.inWholeMicroseconds.toDouble()
  }

  // Snapping only saves the work it costs accuracy for on a copy. Anything that re-encodes decodes
  // the leading group of pictures anyway, so the cut lands where it was asked whatever the
  // tolerance allowed.
  @Test
  fun anEffectedClipTranscodesFromTheCutEvenWithAReachableOpening() {
    val clip =
      Clip(
        source("a"),
        trim = TimeRange(TRIM_START, TRIM_END),
        effects = listOf(Brightness(0.5f)),
        snapWithin = REACHES,
      )
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)

    val lowering = lower(composition, ExportSpec(), openings = mapOf(clip.source to OPENING))

    val plan = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.path shouldBe ExportPath.Transcode
    withClue("the plan blamed ${plan.copyBlockedBy}") {
      (CopyBlocker.ClipHasEffects in plan.copyBlockedBy) shouldBe true
    }
    val render = lowering.graph.shouldNotBeNull()
    render.duration shouldBe TRIM_END - TRIM_START
    render.clips.single().trimStartUs shouldBe TRIM_START.inWholeMicroseconds.toDouble()
  }

  // Every HDR clip runs the shared tone curve before the composite, so a source this backend can
  // neither encode nor copy is brought down to SDR, and the verdict says so.
  @Test
  fun hdrToneMapsByDefaultWhenItCanNeitherEncodeNorCopy() {
    val clip = Clip(source("a"))
    val lowering = lower(compositionOf(listOf(clip)), infos = mapOf(clip.source to info(hdr = HdrTransfer.Hlg)))

    val adjustments = lowering.verdict.shouldBeInstanceOf<Verdict.Degraded>().adjustments
    adjustments.map { it.kind } shouldBe listOf(AdjustmentKind.HdrToneMapped)
    val render = lowering.graph.shouldNotBeNull()
    render.hdrTransfer.shouldBeNull()
    render.clips.single().toneMapFrom shouldBe HdrTransfer.Hlg
  }

  // ffmpeg and the mobile backends stream-copy an untouched clip straight through. This pipeline
  // now can too: mediabunny reads the source's packets and writes them into a new container with
  // no decode, draw or encode step, so a request for exactly what the source already is claims it.
  @Test
  fun untouchedCompositionClaimsACopy() {
    val composition =
      Composition(tracks = listOf(Track(listOf(Clip(source("a"))))), audio = AudioSpec.Keep)
    val verdict = lower(composition, ExportSpec()).verdict
    verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.estimate.isCopy shouldBe true
  }

  // mediabunny's writer carries VP8 and Vorbis into mp4, which is more than the shared mp4 baseline
  // the other backends read, so the divergence is this backend's to claim and to prove.
  @Test
  fun anUntouchedVp8ClipCopiesBecauseMediabunnyCarriesIt() {
    val clip = Clip(source("a"))
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)
    val infos =
      mapOf(
        clip.source to
          info(
            codec = "vp8",
            audio =
              AudioTrackInfo(
                AudioTrackId(1),
                trackCodecOf("vorbis"),
                48_000,
                2,
                null,
                language = null,
                isDefault = true,
              ),
          ),
      )

    val verdict = lower(composition, ExportSpec(), infos).verdict

    verdict.shouldBeInstanceOf<Verdict.Capable>().plan.path shouldBe ExportPath.Copy
  }

  // On a copy, ExportPlanner reports the source's own codec in output.videoCodec rather than the
  // ladder's pick, and VideoCodec has entries webCodecString/muxCodecKey never encode. Planning
  // must succeed rather than throw
  // building fields an encode never runs, and render.videoEncoding has to say so rather than disagree
  // with the mp4 a copy actually writes.
  @Test
  fun anUntouchedVp8OrAv1SourcePlansWithoutThrowing() {
    for ((codecName, expected) in listOf("vp8" to VideoCodec.Vp8, "av01" to VideoCodec.Av1)) {
      val clip = Clip(source("a"))
      val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)
      val lowering = lower(composition, ExportSpec(), infos = mapOf(clip.source to info(codec = codecName)))

      val plan = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>().plan
      withClue("codec $codecName") { plan.output.videoCodec shouldBe expected }
      withClue("codec $codecName") {
        lowering.graph
          .shouldNotBeNull()
          .videoEncoding
          .shouldBeNull()
      }
    }
  }

  // muxerAccepts refusing a codec falls back to a normal transcode rather than a refusal or a broken
  // copy. Audio is off here to isolate that fallback from anything about audio.
  @Test
  fun uncopyableCodecStillPlansTranscode() {
    val clip = Clip(source("a"))
    val spec = ExportSpec(videoCodec = VideoCodec.Auto, audioCodec = AudioCodec.None)
    val verdict = lower(compositionOf(listOf(clip)), spec, infos = mapOf(clip.source to info(codec = "theora"))).verdict
    verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.estimate.isCopy shouldBe false
  }

  @Test
  fun aLongCopyStillCopies() {
    val lowering = mixExport(spec = ExportSpec())

    lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    lowering.graph
      .shouldNotBeNull()
      .videoEncoding
      .shouldBeNull()
  }

  private companion object {
    // The sync sample a copy would open on, four hundred milliseconds back from the cut, with a
    // tolerance either side of that gap so neither answer is the one a broken snap gives anyway.
    val OPENING = 300.milliseconds
  }
}

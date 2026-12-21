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
import dev.jordond.filmstrip.export.Container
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

class BrowserPlannerCopyTest : BrowserPlannerCase() {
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

  @Test
  fun untouchedCompositionClaimsACopy() {
    val composition =
      Composition(tracks = listOf(Track(listOf(Clip(source("a"))))), audio = AudioSpec.Keep)
    val verdict = lower(composition, ExportSpec()).verdict
    verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.estimate.isCopy shouldBe true
  }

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

    val plan = verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.path shouldBe ExportPath.Copy
    plan.output.container shouldBe Container.WebM
  }

  @Test
  fun anUntouchedH264ClipCopiesIntoMp4AndAnAskedMovStaysAMov() {
    val clip = Clip(source("a"))
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)
    val infos = mapOf(clip.source to info())

    val none = lower(composition, ExportSpec(), infos).verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    val mov =
      lower(composition, ExportSpec(container = Container.Mov), infos)
        .verdict
        .shouldBeInstanceOf<Verdict.Capable>()
        .plan

    none.output.container shouldBe Container.Mp4
    mov.path shouldBe ExportPath.Copy
    mov.output.container shouldBe Container.Mov
  }

  @Test
  fun aTurnedVp9ClipCopiesIntoMp4AndTranscodesUprightIntoWebm() {
    val clip = Clip(source("a"))
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)
    val infos = mapOf(clip.source to info(codec = "vp09", rotation = 90))

    val none = lower(composition, ExportSpec(), infos).verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    val webm =
      lower(
        composition,
        ExportSpec(container = Container.WebM),
        infos,
      ).verdict.shouldBeInstanceOf<Verdict.Capable>().plan

    none.path shouldBe ExportPath.Copy
    none.output.container shouldBe Container.Mp4
    webm.path shouldBe ExportPath.Transcode
    webm.output.container shouldBe Container.WebM
  }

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
    val OPENING = 300.milliseconds
  }
}

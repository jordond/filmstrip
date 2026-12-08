package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.VideoQuality
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.encode.resolveVideoBitrate
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.webcodecs.internal.BROWSER_OPUS_ENCODER
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

class BrowserPlannerCodecTest : BrowserPlannerCase() {
  @Test
  fun encoderRunsAtThePlannedBitrate() {
    val lowering = lower(compositionOf(listOf(Clip(source("a")))), spec = videoSpec(heightPx = 720))
    val plan = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>().plan

    plan.output.bitrate shouldBe
      resolveVideoBitrate(VideoQuality.High, VideoCodec.H264, Size(1280, 720), FrameRate.of(30))
    lowering.graph
      .shouldNotBeNull()
      .bitrate
      .toLong() shouldBe
      plan.output.bitrate
        ?.bitsPerSecond
  }

  @Test
  fun missingCodecFallsBack() {
    val spec = ExportSpec(videoCodec = VideoCodec.Hevc, audioCodec = AudioCodec.None)
    val verdict = lower(compositionOf(listOf(Clip(source("a")))), spec).verdict
    verdict.shouldBeInstanceOf<Verdict.Degraded>()
    verdict.plan.output.videoCodec shouldBe VideoCodec.H264
    verdict.adjustments.any { it.kind == AdjustmentKind.CodecFallback } shouldBe true
  }

  @Test
  fun autoWalksThisBackendsOwnLadderToTheEncoderThatIsActuallyThere() {
    val clip = Clip(source("a"))
    val spec = ExportSpec(videoCodec = VideoCodec.Auto, audioCodec = AudioCodec.None)
    val vp9AndHevcOnly = device(VideoCodec.Vp9, VideoCodec.Hevc)
    val ask = Ask(spec, vp9AndHevcOnly, mapOf(clip.source to info()), undecodable = emptyMap())
    val verdict = planner.lower(compositionOf(listOf(clip)), ask).verdict
    verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.videoCodec shouldBe VideoCodec.Vp9
  }

  @Test
  fun strictMissingCodecRefuses() {
    val spec = ExportSpec(videoCodec = VideoCodec.Hevc, audioCodec = AudioCodec.None, strict = true)
    val verdict = lower(compositionOf(listOf(Clip(source("a")))), spec).verdict
    verdict.shouldBeInstanceOf<Verdict.Incapable>()
    verdict.reasons.any { it is FilmstripError.NoEncoder } shouldBe true
  }

  @Test
  fun vp9GoesToMp4() {
    val spec = ExportSpec(videoCodec = VideoCodec.Vp9, audioCodec = AudioCodec.None)
    val lowering = lower(compositionOf(listOf(Clip(source("a")))), spec)
    lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    lowering.graph
      .shouldNotBeNull()
      .container shouldBe Container.Mp4
  }

  @Test
  fun aacAskedWithOnlyOpusListedFallsBackToOpus() {
    val lowering =
      audioExport(ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.Aac), listOf(BROWSER_OPUS_ENCODER))

    val adjustment =
      lowering.verdict
        .shouldBeInstanceOf<Verdict.Degraded>()
        .adjustments
        .single()
    adjustment.kind shouldBe AdjustmentKind.CodecFallback
    adjustment.requested shouldBe AudioCodec.Aac.toString()
    adjustment.resolved shouldBe AudioCodec.Opus.toString()
    lowering.graph.shouldNotBeNull().audioCodec shouldBe AudioCodec.Opus
  }

  @Test
  fun vp9WithAacAndOpusListedPlansAacInMp4() {
    val encoders = listOf(BROWSER_AAC_ENCODER, BROWSER_OPUS_ENCODER)

    val auto = audioExport(ExportSpec(videoCodec = VideoCodec.Vp9), encoders)
    val aac = audioExport(ExportSpec(videoCodec = VideoCodec.Vp9, audioCodec = AudioCodec.Aac), encoders)

    auto.verdict.shouldBeInstanceOf<Verdict.Capable>()
    auto.graph.shouldNotBeNull().audioCodec shouldBe AudioCodec.Aac
    auto.graph.shouldNotBeNull().container shouldBe Container.Mp4
    aac.verdict.shouldBeInstanceOf<Verdict.Capable>()
    aac.graph.shouldNotBeNull().audioCodec shouldBe AudioCodec.Aac
    aac.graph.shouldNotBeNull().container shouldBe Container.Mp4
  }

  @Test
  fun vp9WithOnlyOpusListedPlansOpusInMp4() {
    val lowering = audioExport(ExportSpec(videoCodec = VideoCodec.Vp9), listOf(BROWSER_OPUS_ENCODER))

    lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    lowering.graph.shouldNotBeNull().audioCodec shouldBe AudioCodec.Opus
    lowering.graph.shouldNotBeNull().container shouldBe Container.Mp4
  }

  @Test
  fun anH264ExportKeepsAacWhereBothAreListed() {
    val lowering =
      audioExport(ExportSpec(videoCodec = VideoCodec.H264), listOf(BROWSER_AAC_ENCODER, BROWSER_OPUS_ENCODER))

    lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    lowering.graph.shouldNotBeNull().audioCodec shouldBe AudioCodec.Aac
    lowering.graph.shouldNotBeNull().container shouldBe Container.Mp4
  }

  @Test
  fun audioOnlyOpusPlansMp4() {
    val lowering = audioExport(ExportSpec(), listOf(BROWSER_OPUS_ENCODER), AudioSpec.AudioOnly)

    val render = lowering.graph.shouldNotBeNull()
    render.audioCodec shouldBe AudioCodec.Opus
    render.container shouldBe Container.Mp4
  }

  @Test
  fun audioOnlyAskingForVp9KeepsAacOnAnAacOnlyDevice() {
    val lowering =
      audioExport(ExportSpec(videoCodec = VideoCodec.Vp9), listOf(BROWSER_AAC_ENCODER), AudioSpec.AudioOnly)

    lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    val render = lowering.graph.shouldNotBeNull()
    render.audioCodec shouldBe AudioCodec.Aac
    render.container shouldBe Container.Mp4
  }
}

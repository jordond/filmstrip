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

/**
 * Which codec, container and bitrate the browser planner settles on.
 *
 * Covers fallbacks down the ladder, strict asks and the audio codec each container takes.
 */
class BrowserPlannerCodecTest : BrowserPlannerCase() {
  // mediabunny is handed a number off the plan, never a Quality, which it would run as a quantizer instead.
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

  // Proves this backend's own registered ladder, BROWSER_LADDER, not a copy of it: a device
  // without H264 has to fall through to Vp9 before Hevc, so Auto resolving to Vp9 here means the
  // real ladder the planner and this assertion share is still ordered [H264, Vp9, Hevc].
  @Test
  fun autoWalksThisBackendsOwnLadderToTheEncoderThatIsActuallyThere() {
    val clip = Clip(source("a"))
    val spec = ExportSpec(videoCodec = VideoCodec.Auto, audioCodec = AudioCodec.None)
    val vp9AndHevcOnly = device(VideoCodec.Vp9, VideoCodec.Hevc)
    val ask = Ask(spec, vp9AndHevcOnly, mapOf(clip.source to info()))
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
  fun vp9GoesToWebm() {
    val spec = ExportSpec(videoCodec = VideoCodec.Vp9, audioCodec = AudioCodec.None)
    val lowering = lower(compositionOf(listOf(Clip(source("a")))), spec)
    lowering.verdict.shouldBeInstanceOf<Verdict.Capable>()
    lowering.graph
      .shouldNotBeNull()
      .container shouldBe Container.WebM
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

  // WebM carries no AAC, so a VP9 export writes Opus even where the browser encodes both.
  @Test
  fun vp9WithAacAndOpusListedPlansOpus() {
    val encoders = listOf(BROWSER_AAC_ENCODER, BROWSER_OPUS_ENCODER)

    val auto = audioExport(ExportSpec(videoCodec = VideoCodec.Vp9), encoders)
    val aac = audioExport(ExportSpec(videoCodec = VideoCodec.Vp9, audioCodec = AudioCodec.Aac), encoders)

    auto.verdict.shouldBeInstanceOf<Verdict.Capable>()
    auto.graph.shouldNotBeNull().audioCodec shouldBe AudioCodec.Opus
    auto.graph.shouldNotBeNull().container shouldBe Container.WebM
    val fallback =
      aac.verdict
        .shouldBeInstanceOf<Verdict.Degraded>()
        .adjustments
        .single()
    fallback.kind shouldBe AdjustmentKind.CodecFallback
    fallback.resolved shouldBe AudioCodec.Opus.toString()
    aac.graph.shouldNotBeNull().audioCodec shouldBe AudioCodec.Opus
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
  fun audioOnlyOpusPlansWebm() {
    val lowering = audioExport(ExportSpec(), listOf(BROWSER_OPUS_ENCODER), AudioSpec.AudioOnly)

    val render = lowering.graph.shouldNotBeNull()
    render.audioCodec shouldBe AudioCodec.Opus
    render.container shouldBe Container.WebM
  }

  // The video codec asked for writes no file here, so the container follows the audio and mp4 keeps AAC.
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

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.webcodecs.internal.interop.HDR_VP9_CODEC
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

class BrowserPlannerHdrTest : BrowserPlannerCase() {
  @Test
  fun keepingHdrOnASourceThatCarriesItIsRefusedRatherThanSilentlyMisencoded() {
    val clip = Clip(source("a"))
    val spec = ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.None, hdr = HdrMode.KeepHdr)
    val verdict =
      lower(
        compositionOf(listOf(clip)),
        spec,
        infos = mapOf(clip.source to info(hdr = HdrTransfer.Hlg)),
      ).verdict
    verdict.shouldBeInstanceOf<Verdict.Incapable>()
  }

  @Test
  fun aToneMappedRenderNamesEachClipsOwnTransfer() {
    val hdr = Clip(source("a"))
    val sdr = Clip(source("b"))
    val infos = mapOf(hdr.source to info(hdr = HdrTransfer.Pq), sdr.source to info())

    val render = lower(compositionOf(listOf(hdr, sdr)), infos = infos).graph.shouldNotBeNull()

    render.clips.map { it.toneMapFrom } shouldBe listOf(HdrTransfer.Pq, null)
  }

  @Test
  fun aSourceWhoseGradeCannotBeReadIsRefusedByNameWhenToneMapped() {
    val clip = Clip(source("a"))
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)
    val infos = mapOf(clip.source to info(hdr = HdrTransfer.Hlg, codec = "mpeg2video"))

    listOf(HdrMode.Auto, HdrMode.ToneMapToSdr).forEach { mode ->
      val verdict = lower(composition, ExportSpec(hdr = mode), infos, opaque = setOf(clip.source)).verdict

      val reasons = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons
      withClue("$mode was refused with ${reasons.map { it.message }}, which does not name the source") {
        reasons.any { it.message.contains("opaque frame") } shouldBe true
      }
    }
  }

  @Test
  fun anUntouchedHdrClipCopiesRatherThanBeingRefused() {
    val clip = Clip(source("a"))
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)
    val infos = mapOf(clip.source to info(hdr = HdrTransfer.Hlg, codec = "hvc1"))

    val lowering = lower(composition, ExportSpec(), infos)

    val plan = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.path shouldBe ExportPath.Copy
    val render = lowering.graph.shouldNotBeNull()
    render.hdrTransfer shouldBe HdrTransfer.Hlg
    withClue("a copy opens no encoder, so it names no codec string") { render.videoEncoding.shouldBeNull() }
  }

  @Test
  fun aSourceWhoseGradeCannotBeReadIsRefusedByName() {
    val clip = Clip(source("a"))
    val spec = ExportSpec(hdr = HdrMode.KeepHdr)
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)
    val infos = mapOf(clip.source to info(hdr = HdrTransfer.Hlg, codec = "mpeg2video"))

    val verdict =
      lower(
        composition,
        spec,
        infos,
        device(VideoCodec.H264, VideoCodec.Vp9, supportsHdrEncoding = false),
        opaque = setOf(clip.source),
      ).verdict

    val reasons = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons
    withClue("the refusal was ${reasons.map { it.message }}, which does not say the source is the reason") {
      reasons.any { it.message.contains("opaque frame") } shouldBe true
    }
  }

  @Test
  fun aDeviceWithNoHdrEncoderIsStillRefusedInItsOwnWords() {
    val clip = Clip(source("a"))
    val spec = ExportSpec(hdr = HdrMode.KeepHdr)
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)
    val infos = mapOf(clip.source to info(hdr = HdrTransfer.Hlg, codec = "mpeg2video"))

    val verdict = lower(composition, spec, infos).verdict

    val reasons = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons
    withClue("the refusal blamed the source where the device is what has no encoder") {
      reasons.none { it.message.contains("opaque frame") } shouldBe true
    }
  }

  @Test
  fun keepingHdrPinsTheCodecToVp9WhenTheDeviceCanEncodeIt() {
    val clip = Clip(source("a"))
    val spec = ExportSpec(hdr = HdrMode.KeepHdr)
    val device = device(VideoCodec.H264, VideoCodec.Vp9, VideoCodec.Hevc, supportsHdrEncoding = true)
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)
    val infos = mapOf(clip.source to info(hdr = HdrTransfer.Hlg, codec = "mpeg2video"))

    val lowering = lower(composition, spec, infos, device)

    val plan = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.path shouldBe ExportPath.Transcode
    plan.output.videoCodec shouldBe VideoCodec.Vp9
    lowering.graph.shouldNotBeNull().hdrTransfer shouldBe HdrTransfer.Hlg
    lowering.graph?.videoEncoding?.encoderCodec shouldBe HDR_VP9_CODEC
  }

  @Test
  fun aCappedPreviewOfACopiedGradeLowersOnTheTenBitStringWithNoEncoderForIt() {
    val clip = Clip(source("a"))
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)
    val infos = mapOf(clip.source to info(hdr = HdrTransfer.Pq))

    for (device in listOf(device(), device(VideoCodec.H264))) {
      val ask = Ask(ExportSpec(heightPx = 720), device, infos, grade = ResolvedHdr.Keep, undecodable = emptyMap())

      val render = planner.lower(composition, ask).graph.shouldNotBeNull()

      render.hdrTransfer shouldBe HdrTransfer.Pq
      render.videoEncoding?.encoderCodec shouldBe HDR_VP9_CODEC
    }
  }
}

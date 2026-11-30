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

/**
 * How the browser planner answers an HDR source: kept, tone mapped, copied or refused by name.
 *
 * Each case plans against stated capabilities and reads the verdict and the render it names.
 */
class BrowserPlannerHdrTest : BrowserPlannerCase() {
  // An HDR source goes through the same HdrMode negotiation media3 and AVFoundation use, so it is
  // never drawn and encoded as if it were SDR with nothing in the verdict saying so.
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

  // A tone map reads each clip by its own transfer, so a PQ clip beside an SDR one runs the curve
  // and the SDR clip is uploaded as it is.
  @Test
  fun aToneMappedRenderNamesEachClipsOwnTransfer() {
    val hdr = Clip(source("a"))
    val sdr = Clip(source("b"))
    val infos = mapOf(hdr.source to info(hdr = HdrTransfer.Pq), sdr.source to info())

    val render = lower(compositionOf(listOf(hdr, sdr)), infos = infos).graph.shouldNotBeNull()

    render.clips.map { it.toneMapFrom } shouldBe listOf(HdrTransfer.Pq, null)
  }

  // A tone map reads the planes a kept grade does, so a clip whose frames come out opaque cannot be
  // brought down to SDR either, and the refusal names the source on every mode that would.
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

  // An untouched clip needs no WebGL pass at all, so mediabunny's packet copy carries HDR through
  // whatever this backend's own encoder can do, and the grade is kept rather than tone mapped.
  @Test
  fun anUntouchedHdrClipCopiesRatherThanBeingRefused() {
    val clip = Clip(source("a"))
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)
    val infos = mapOf(clip.source to info(hdr = HdrTransfer.Hlg, codec = "hvc1"))

    val lowering = lower(composition, ExportSpec(), infos)

    val plan = lowering.verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.path shouldBe ExportPath.Copy
    // The copy carries the source's own grade, and the render says which one so the muxer tags it
    // rather than guessing. Claiming Capable alone would pass just as well for a silent SDR write.
    val render = lowering.graph.shouldNotBeNull()
    render.hdrTransfer shouldBe HdrTransfer.Hlg
    withClue("a copy opens no encoder, so it names no codec string") { render.videoEncoding.shouldBeNull() }
  }

  // A browser's default decoder keeps an HDR frame opaque above some size, and HEVC has no software
  // decoder here at all, so a device that really does encode HDR can still meet a clip whose grade
  // it cannot read. The engine takes the encoder away for that composition, and the refusal has to
  // say the source is the reason rather than repeat the device's own answer back.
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

  // Nothing about a source is wrong when the device simply has no HDR encoder, so the refusal stays
  // the shared negotiator's rather than being rewritten into one about a clip.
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

  // There is no browser encoder for HEVC Main10, so an HDR export that has to encode pins the
  // ladder to VP9 Profile 2 rather than the HEVC the mobile backends use. The source carries a
  // codec this backend cannot copy, which is what forces the encode this test is actually about.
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
    // The codec alone does not settle the bit depth: VP9 Profile 0 is 8-bit and would write an SDR
    // stream into a file tagged BT.2020.
    lowering.graph?.videoEncoding?.encoderCodec shouldBe HDR_VP9_CODEC
  }

  // The source would copy, which is how the export keeps its grade, and only the cap reaches for an encoder.
  @Test
  fun aCappedPreviewOfACopiedGradeLowersOnTheTenBitStringWithNoEncoderForIt() {
    val clip = Clip(source("a"))
    val composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep)
    val infos = mapOf(clip.source to info(hdr = HdrTransfer.Pq))

    for (device in listOf(device(), device(VideoCodec.H264))) {
      val ask = Ask(ExportSpec(heightPx = 720), device, infos, grade = ResolvedHdr.Keep)

      val render = planner.lower(composition, ask).graph.shouldNotBeNull()

      render.hdrTransfer shouldBe HdrTransfer.Pq
      render.videoEncoding?.encoderCodec shouldBe HDR_VP9_CODEC
    }
  }
}

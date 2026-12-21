package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

class HdrPlanTest {
  private val fixture = PlannerFixture()
  private val encodesHdr = fixture.device(hdr = true)
  private val needsSdr =
    object : EffectSpec {
      override val id = EffectId("test.needsSdr")
      override val requiresSdr = true
    }

  @Test
  fun `hdr is tone-mapped when the device can neither encode it nor copy it across`() {
    val verdict = fixture.plan(composition(fixture.clip(hdr = HdrTransfer.Hlg)), containers = MUXER_REFUSES_COPY)

    val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
    val adjustment = degraded.adjustments.single()
    adjustment.kind shouldBe AdjustmentKind.HdrToneMapped
    adjustment.message shouldBe "This device cannot encode HDR, so the grade is tone-mapped to SDR."
  }

  @Test
  fun `an engine that cannot tone map still reports having no hdr path`() {
    val edit = composition(fixture.clip(hdr = HdrTransfer.Pq, effects = listOf(needsSdr)))

    fixture
      .plan(edit, device = encodesHdr, canToneMap = false)
      .shouldBeInstanceOf<Verdict.Incapable>()
      .reasons
      .single()
      .toString() shouldContain "neither encode it nor tone-map it"
  }

  @Test
  fun `an auto export tone-maps and reports it when the edit is what forced the encode`() {
    val verdict = fixture.plan(composition(fixture.clip(hdr = HdrTransfer.Hlg, effects = listOf(Brightness(0.5f)))))

    val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
    degraded.plan.path shouldBe ExportPath.Transcode
    val adjustment = degraded.adjustments.single()
    adjustment.kind shouldBe AdjustmentKind.HdrToneMapped
    adjustment.requested shouldBe HdrMode.Auto.name
    adjustment.resolved shouldBe HdrMode.ToneMapToSdr.name
    adjustment.message shouldBe "This device cannot encode HDR, so the grade is tone-mapped to SDR."
  }

  @Test
  fun `the tone map an auto export reports is the one the composition resolves to`() {
    val resolved = fixture.resolve(composition(fixture.clip(hdr = HdrTransfer.Hlg, effects = listOf(Brightness(0.5f)))))

    resolved.hdr shouldBe ResolvedHdr.ToneMap
    resolved.hdrTransfer shouldBe null
  }

  @Test
  fun `an auto export keeps the grade through a copy on a device with no hdr encoder`() {
    val verdict = fixture.plan(composition(fixture.clip(hdr = HdrTransfer.Pq)))

    val plan = verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.path shouldBe ExportPath.Copy
    plan.copyBlockedBy.shouldBeEmpty()
  }

  @Test
  fun `an auto export that encodes the grade itself reports nothing`() {
    val composition = composition(fixture.clip(hdr = HdrTransfer.Pq, effects = listOf(Brightness(0.5f))))
    val verdict = fixture.plan(composition, device = fixture.device(hdr = true))

    val plan = verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.path shouldBe ExportPath.Transcode
    plan.output.videoCodec shouldBe VideoCodec.Hevc
    fixture.resolve(composition, device = fixture.device(hdr = true)).hdrTransfer shouldBe HdrTransfer.Pq
  }

  @Test
  fun `a mixed grade on a device with no hdr encoder still blames the mix`() {
    val verdict = fixture.plan(composition(fixture.clip(hdr = HdrTransfer.Pq), fixture.clip()))

    val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
    val adjustment = degraded.adjustments.single()
    adjustment.kind shouldBe AdjustmentKind.HdrToneMapped
    adjustment.message shouldBe
      "These sources do not share one HDR transfer, so no single grade describes the output and " +
      "they are tone-mapped to SDR together."
  }

  @Test
  fun `an asked-for tone map reports nothing on a device that could not have kept the grade`() {
    val verdict =
      fixture.plan(
        composition(fixture.clip(hdr = HdrTransfer.Hlg, effects = listOf(Brightness(0.5f)))),
        ExportSpec(hdr = HdrMode.ToneMapToSdr),
      )

    verdict.shouldBeInstanceOf<Verdict.Capable>().plan.path shouldBe ExportPath.Transcode
  }

  @Test
  fun `a strict auto export refuses the tone map it did not ask for`() {
    val verdict =
      fixture.plan(
        composition(fixture.clip(hdr = HdrTransfer.Hlg, effects = listOf(Brightness(0.5f)))),
        ExportSpec(strict = true),
      )

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.shouldBeRefusedFor(CompositionProblem.StrictRefused(AdjustmentKind.HdrToneMapped)).message shouldBe
      "This device cannot encode HDR, so the grade is tone-mapped to SDR."
  }

  @Test
  fun `an asked-for tone map is not an adjustment`() {
    val verdict =
      fixture.plan(
        composition(fixture.clip(hdr = HdrTransfer.Hlg)),
        ExportSpec(hdr = HdrMode.ToneMapToSdr),
        device = fixture.device(hdr = true),
      )

    verdict.shouldBeInstanceOf<Verdict.Capable>()
  }

  @Test
  fun `a strict export survives the tone map it asked for`() {
    val verdict =
      fixture.plan(
        composition(fixture.clip(hdr = HdrTransfer.Hlg)),
        ExportSpec(hdr = HdrMode.ToneMapToSdr, strict = true),
        device = fixture.device(hdr = true),
      )

    verdict.shouldBeInstanceOf<Verdict.Capable>()
  }

  @Test
  fun `hdr is kept when the device can encode it on the only codec that can carry it`() {
    val verdict = fixture.plan(composition(fixture.clip(hdr = HdrTransfer.Hlg)), device = fixture.device(hdr = true))

    verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.videoCodec shouldBe VideoCodec.Hevc
  }

  @Test
  fun `asking for h264 on an hdr export reports the codec it had to use instead`() {
    val verdict =
      fixture.plan(
        composition(fixture.clip(hdr = HdrTransfer.Hlg)),
        ExportSpec(videoCodec = VideoCodec.H264, hdr = HdrMode.KeepHdr),
        device = fixture.device(hdr = true),
      )

    val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
    degraded.plan.output.videoCodec shouldBe VideoCodec.Hevc
    degraded.adjustments.single().kind shouldBe AdjustmentKind.CodecFallback
  }

  @Test
  fun `keeping hdr on a device that can neither encode it nor copy it across is refused`() {
    val verdict =
      fixture.plan(
        composition(fixture.clip(hdr = HdrTransfer.Hlg)),
        ExportSpec(hdr = HdrMode.KeepHdr),
        containers = MUXER_REFUSES_COPY,
      )

    verdict.shouldBeInstanceOf<Verdict.Incapable>()
  }

  @Test
  fun `an engine that can do none of the three refuses a graded source rather than flattening it`() {
    val composition = composition(fixture.clip(hdr = HdrTransfer.Pq))
    val verdict =
      fixture
        .planner(canToneMap = false, containers = MUXER_REFUSES_COPY)
        .negotiate(
          composition,
          Ask(ExportSpec(), fixture.device(), fixture.infos(composition), undecodable = emptyMap()),
        ).verdict

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.shouldBeRefusedFor(CompositionProblem.HdrGradeConflict).message shouldBe
      "This source carries an HDR grade and this engine can neither encode it nor tone-map it, so " +
      "there is nowhere to put it."
  }

  @Test
  fun `a kept grade never asks for the tone map limit`() {
    var asked = 0
    val composition = composition(fixture.clip(hdr = HdrTransfer.Pq, effects = listOf(Brightness(0.5f))))
    val infos = fixture.infos(composition)
    val device = fixture.device(hdr = true)
    val planner =
      fixture.planner(
        toneMapLimit = {
          asked++
          TONE_MAP_LIMIT
        },
      )

    planner
      .negotiate(
        composition,
        Ask(ExportSpec(), device, infos, undecodable = emptyMap()),
      ).verdict
      .shouldBeInstanceOf<Verdict.Capable>()
    planner
      .negotiate(composition, Ask(ExportSpec(hdr = HdrMode.KeepHdr), device, infos, undecodable = emptyMap()))
      .verdict
      .shouldBeInstanceOf<Verdict.Capable>()

    asked shouldBe 0
  }

  @Test
  fun `a tone map asks for the limit once and refuses by its name`() {
    var asked = 0
    val composition = composition(fixture.clip(hdr = HdrTransfer.Pq, effects = listOf(Brightness(0.5f))))
    val planner =
      fixture.planner(
        toneMapLimit = {
          asked++
          TONE_MAP_LIMIT
        },
      )

    val verdict =
      planner
        .negotiate(
          composition,
          Ask(ExportSpec(), fixture.device(), fixture.infos(composition), undecodable = emptyMap()),
        ).verdict

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.shouldBeRefusedFor(CompositionProblem.HdrGradeConflict).message shouldBe TONE_MAP_LIMIT
    asked shouldBe 1
  }

  @Test
  fun `a still is not one of the sdr sources the limit is asked about`() {
    var asked: List<MediaSource>? = null
    val video = fixture.clip()
    val composition = composition(fixture.clip(hdr = HdrTransfer.Pq), video, fixture.imageClip())
    val planner =
      fixture.planner(
        toneMapLimit = {
          asked = it
          null
        },
      )

    planner.negotiate(
      composition,
      Ask(ExportSpec(), fixture.device(), fixture.infos(composition), undecodable = emptyMap()),
    )

    asked shouldBe listOf(video.source)
  }

  @Test
  fun `a refused kept grade does not name the tone map limit`() {
    val composition = composition(fixture.clip(hdr = HdrTransfer.Pq, effects = listOf(Brightness(0.5f))))
    val planner = fixture.planner(toneMapLimit = { TONE_MAP_LIMIT })

    val verdict =
      planner
        .negotiate(
          composition,
          Ask(
            ExportSpec(hdr = HdrMode.KeepHdr),
            fixture.device(),
            fixture.infos(composition),
            undecodable = emptyMap(),
          ),
        ).verdict

    val reason = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    reason.shouldBeRefusedFor(CompositionProblem.HdrGradeConflict).message shouldNotBe TONE_MAP_LIMIT
  }

  @Test
  fun `an sdr source is never tone-mapped whatever was asked for`() {
    val resolved = fixture.resolve(composition(fixture.clip()), ExportSpec(hdr = HdrMode.ToneMapToSdr))

    resolved.hdr shouldBe ResolvedHdr.Keep
  }

  @Test
  fun `an sdr source keeps the copy it was planned for`() {
    val verdict = fixture.plan(composition(fixture.clip()), ExportSpec(hdr = HdrMode.ToneMapToSdr))

    verdict.shouldBeInstanceOf<Verdict.Capable>().plan.path shouldBe ExportPath.Copy
  }

  @Test
  fun `sources that disagree about the transfer refuse to keep either grade`() {
    val verdict =
      fixture.plan(
        composition(fixture.clip(hdr = HdrTransfer.Hlg), fixture.clip(hdr = HdrTransfer.Pq)),
        ExportSpec(hdr = HdrMode.KeepHdr),
        device = fixture.device(hdr = true),
      )

    val error = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    error.shouldBeRefusedFor(CompositionProblem.HdrGradeConflict).message shouldBe
      "These sources do not share one HDR transfer, so no single grade describes the output. Use " +
      "HdrMode.Auto or HdrMode.ToneMapToSdr to bring them down to SDR together."
  }

  @Test
  fun `an hdr clip beside an sdr clip refuses to keep the grade`() {
    val verdict =
      fixture.plan(
        composition(fixture.clip(hdr = HdrTransfer.Pq), fixture.clip()),
        ExportSpec(hdr = HdrMode.KeepHdr),
        device = fixture.device(hdr = true),
      )

    val error = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.single()
    error.shouldBeRefusedFor(CompositionProblem.HdrGradeConflict).message shouldBe
      "These sources do not share one HDR transfer, so no single grade describes the output. Use " +
      "HdrMode.Auto or HdrMode.ToneMapToSdr to bring them down to SDR together."
  }

  @Test
  fun `mixed grades tone-map together rather than mislabelling the output`() {
    val verdict =
      fixture.plan(composition(fixture.clip(hdr = HdrTransfer.Pq), fixture.clip()), device = fixture.device(hdr = true))

    val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
    val adjustment = degraded.adjustments.single()
    adjustment.kind shouldBe AdjustmentKind.HdrToneMapped
    adjustment.message shouldBe
      "These sources do not share one HDR transfer, so no single grade describes the output and " +
      "they are tone-mapped to SDR together."
  }

  @Test
  fun `a tone-mapped mix writes no transfer into the output`() {
    val resolved =
      fixture.resolve(
        composition(fixture.clip(hdr = HdrTransfer.Pq), fixture.clip()),
        device = fixture.device(hdr = true),
      )

    resolved.hdr shouldBe ResolvedHdr.ToneMap
    resolved.hdrTransfer shouldBe null
  }

  @Test
  fun `two clips that share a transfer keep it`() {
    val resolved =
      fixture.resolve(
        composition(fixture.clip(hdr = HdrTransfer.Hlg), fixture.clip(hdr = HdrTransfer.Hlg)),
        device = fixture.device(hdr = true),
      )

    resolved.hdr shouldBe ResolvedHdr.Keep
    resolved.hdrTransfer shouldBe HdrTransfer.Hlg
  }

  @Test
  fun `match source under strict re-encodes an unnamed hdr codec with nothing to report`() {
    val verdict =
      fixture.plan(
        composition(fixture.clip(hdr = HdrTransfer.Hlg, codec = "apcn")),
        ExportSpec(videoCodec = VideoCodec.MatchSource, strict = true),
        device = fixture.device(hdr = true),
      )

    val plan = verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.output.videoCodec shouldBe VideoCodec.Hevc
    plan.path shouldBe ExportPath.Transcode
    plan.copyBlockedBy shouldContain CopyBlocker.SourceCodecUnnameable
  }

  @Test
  fun `match source under strict copies a named hdr codec`() {
    val verdict =
      fixture.plan(
        composition(fixture.clip(hdr = HdrTransfer.Hlg, codec = "hvc1")),
        ExportSpec(videoCodec = VideoCodec.MatchSource, strict = true),
        device = fixture.device(hdr = true),
      )

    val plan = verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.output.videoCodec shouldBe VideoCodec.Hevc
    plan.path shouldBe ExportPath.Copy
  }
}

private const val TONE_MAP_LIMIT = "This device cannot run the tone map."

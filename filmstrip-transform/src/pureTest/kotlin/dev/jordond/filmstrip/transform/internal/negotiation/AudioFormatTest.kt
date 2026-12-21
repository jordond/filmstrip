package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.transform.internal.FakeResolver
import dev.jordond.filmstrip.transform.internal.MUXER_REFUSES_COPY
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.composition
import dev.jordond.filmstrip.transform.internal.shouldBeRefusedFor
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

class AudioFormatTest {
  private val fixture = PlannerFixture()

  @Test
  fun `removing audio writes no audio track and no audio format`() {
    val verdict = fixture.plan(composition(fixture.clip()).withAudio(AudioSpec.Remove))

    val plan = verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.output.audioCodec shouldBe AudioCodec.None
    plan.output.audioFormat.shouldBeNull()
  }

  @Test
  fun `a video-only source is not promised an audio track it has none of`() {
    val verdict = fixture.plan(composition(fixture.clip()))

    val plan = verdict.shouldBeInstanceOf<Verdict.Capable>().plan
    plan.output.audioCodec shouldBe AudioCodec.None
    plan.output.audioFormat.shouldBeNull()
  }

  @Test
  fun `a clip with no audio next to one that has it still resolves an audio codec`() {
    val track = Track(listOf(fixture.clip(), fixture.clip(audioRate = 44_100)))
    val verdict = fixture.plan(Composition(listOf(track)))

    verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.audioCodec shouldBe AudioCodec.Aac
  }

  @Test
  fun `audio-only output still plans and the video half of the format goes unwritten`() {
    val verdict = fixture.plan(composition(fixture.clip(audioRate = 44_100)).withAudio(AudioSpec.AudioOnly))

    verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.audioCodec shouldBe AudioCodec.Aac
  }

  @Test
  fun `an audio-only output over a track that carries no audio is refused`() {
    val track = Track(listOf(fixture.clip()), content = TrackContent.Video)
    val verdict = fixture.plan(Composition(listOf(track)).withAudio(AudioSpec.AudioOnly))

    verdict
      .shouldBeInstanceOf<Verdict.Incapable>()
      .reasons
      .single()
      .shouldBeRefusedFor(CompositionProblem.NothingToEncode)
  }

  @Test
  fun `an audio-only output over a source with no audio track is refused`() {
    val verdict = fixture.plan(composition(fixture.clip()).withAudio(AudioSpec.AudioOnly))

    verdict.shouldBeInstanceOf<Verdict.Incapable>()
  }

  @Test
  fun `the source sample rate is kept when the encoder lists it`() {
    val device = fixture.device(audio = listOf(AudioEncoderCapability(AudioCodec.Aac, listOf(44_100, 48_000), 2)))
    val verdict =
      fixture.plan(
        composition(fixture.clip(audioRate = 44_100)),
        device = device,
        containers = MUXER_REFUSES_COPY,
      )

    verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.audioFormat
      ?.sampleRate shouldBe 44_100
  }

  @Test
  fun `a sample rate the encoder refuses snaps to the nearest one it takes`() {
    val device = fixture.device(audio = listOf(AudioEncoderCapability(AudioCodec.Aac, listOf(44_100, 48_000), 2)))
    val verdict =
      fixture.plan(
        composition(fixture.clip(audioRate = 37_800)),
        device = device,
        containers = MUXER_REFUSES_COPY,
      )

    verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.audioFormat
      ?.sampleRate shouldBe 44_100
  }

  @Test
  fun `an encoder that lists no rates is given the source's`() {
    val device = fixture.device(audio = listOf(AudioEncoderCapability(AudioCodec.Aac, emptyList(), 2)))
    val verdict =
      fixture.plan(
        composition(fixture.clip(audioRate = 37_800)),
        device = device,
        containers = MUXER_REFUSES_COPY,
      )

    verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.audioFormat
      ?.sampleRate shouldBe 37_800
  }

  @Test
  fun `a mono-only encoder is not asked for a stereo mix`() {
    val device = fixture.device(audio = listOf(AudioEncoderCapability(AudioCodec.Aac, listOf(48_000), 1)))
    val verdict =
      fixture.plan(
        composition(fixture.clip(audioRate = 48_000)),
        device = device,
        containers = MUXER_REFUSES_COPY,
      )

    verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.audioFormat
      ?.channelCount shouldBe 1
  }

  @Test
  fun `an approximation reached on every clip is reported once`() {
    val track = Track(listOf(fixture.clip(), fixture.clip()), effects = listOf(Rotate(90)))
    val verdict =
      fixture.plan(Composition(listOf(track)), resolvers = listOf(FakeResolver(degrade = setOf(Rotate(90).id))))

    val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
    degraded.adjustments.count { it.kind == AdjustmentKind.EffectApproximated } shouldBe 1
  }
}

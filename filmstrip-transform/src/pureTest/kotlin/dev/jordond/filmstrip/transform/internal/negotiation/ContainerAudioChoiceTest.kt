package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.composition
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

/**
 * How the audio codec follows what the export's container carries.
 */
class ContainerAudioChoiceTest {
  private val fixture = PlannerFixture()

  @Test
  fun `a codec the container does not carry falls to the next encoder it does`() {
    val device = fixture.device(audio = listOf(AAC, OPUS))
    val opusOnly = { codec: AudioCodec -> codec == AudioCodec.Opus }

    val auto = resolveAudioCodec(ExportSpec(), device, silent = false, carried = opusOnly)
    val aac = resolveAudioCodec(ExportSpec(audioCodec = AudioCodec.Aac), device, silent = false, carried = opusOnly)

    auto.codec shouldBe AudioCodec.Opus
    auto.fallback.shouldBeNull()
    val message = "This export's container does not carry Aac, so Opus is used instead."
    aac.fallback.shouldNotBeNull().adjustment shouldBe Adjustment(AdjustmentKind.CodecFallback, "Aac", "Opus", message)
  }

  @Test
  fun `a container that carries none of the device's codecs drops the audio`() {
    val choice = resolveAudioCodec(ExportSpec(), fixture.device(audio = listOf(AAC)), false, carried = { false })

    choice.codec shouldBe AudioCodec.None
    choice.fallback
      .shouldNotBeNull()
      .adjustment.kind shouldBe AdjustmentKind.AudioDropped
  }

  // The webm file a VP9 export writes takes Opus only, and this device encodes AAC alone.
  @Test
  fun `a container that drops the audio is named with the video codec that chose it`() {
    val vp9 = listOf(VideoCodec.Vp9)
    val planner =
      fixture.planner(
        ladder = vp9,
        containers =
          ContainerSupport(
            writes = setOf(Container.Mp4, Container.WebM),
            copies = setOf(Container.Mp4),
            pick = { video, _, _ -> if (video == VideoCodec.Vp9) Container.WebM else Container.Mp4 },
          ),
      )
    val edit = composition(fixture.clip(audioRate = 48_000))
    val device = fixture.device(video = listOf(fixture.encoder(VideoCodec.Vp9)))

    val verdict =
      planner
        .negotiate(edit, Ask(ExportSpec(videoCodec = VideoCodec.Vp9), device, fixture.infos(edit)))
        .verdict
        .shouldBeInstanceOf<Verdict.Degraded>()

    val message =
      "The webm file this Vp9 export writes carries no codec this device encodes audio with, so the export is " +
        "written without audio."
    verdict.adjustments.single() shouldBe Adjustment(AdjustmentKind.AudioDropped, "Auto", "None", message)
  }

  private companion object {
    val AAC = AudioEncoderCapability(AudioCodec.Aac, listOf(48_000), 2)
    val OPUS = AudioEncoderCapability(AudioCodec.Opus, listOf(48_000), 2)
  }
}

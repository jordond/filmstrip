package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

class CrossEngineLadderTest {
  private val fixture = PlannerFixture()

  private val media3Ladder = listOf(VideoCodec.H264, VideoCodec.Hevc)
  private val avFoundationLadder = listOf(VideoCodec.H264, VideoCodec.Hevc)
  private val ffmpegLadder = listOf(VideoCodec.H264, VideoCodec.Hevc)
  private val webCodecsLadder = listOf(VideoCodec.H264, VideoCodec.Vp9, VideoCodec.Hevc)

  @Test
  fun `auto resolves to h264 when every ladder offers it`() {
    val device = fixture.device(video = listOf(VideoCodec.H264, VideoCodec.Hevc, VideoCodec.Vp9).map(fixture::encoder))

    resolvedCodec(media3Ladder, device) shouldBe VideoCodec.H264
    resolvedCodec(avFoundationLadder, device) shouldBe VideoCodec.H264
    resolvedCodec(ffmpegLadder, device) shouldBe VideoCodec.H264
    resolvedCodec(webCodecsLadder, device) shouldBe VideoCodec.H264
  }

  @Test
  fun `without h264 each ladder falls back to what it tries next`() {
    val device = fixture.device(video = listOf(VideoCodec.Hevc, VideoCodec.Vp9).map(fixture::encoder))

    resolvedCodec(media3Ladder, device) shouldBe VideoCodec.Hevc
    resolvedCodec(avFoundationLadder, device) shouldBe VideoCodec.Hevc
    resolvedCodec(ffmpegLadder, device) shouldBe VideoCodec.Hevc
    resolvedCodec(webCodecsLadder, device) shouldBe VideoCodec.Vp9
  }

  private fun resolvedCodec(
    ladder: List<VideoCodec>,
    device: DeviceCapabilities,
  ): VideoCodec {
    val composition =
      Composition(listOf(Track(listOf(fixture.clip(duration = 4_000.milliseconds, bitrate = null)))))
    val export =
      fixture
        .planner(
          resolvers = emptyList(),
          ladder = ladder,
          containers = MUXER_REFUSES_COPY,
        ).negotiate(composition, Ask(ExportSpec(), device, fixture.infos(composition), undecodable = emptyMap()))
    return export.verdict
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.output.videoCodec
  }
}

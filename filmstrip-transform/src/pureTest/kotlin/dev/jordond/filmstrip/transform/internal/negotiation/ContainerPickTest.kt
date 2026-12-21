package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Container
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class ContainerPickTest {
  private val everything = ContainerSupport(ALL, ALL)

  @Test
  fun `a codec only webm carries picks webm`() {
    pick(video = VideoCodec.Vp8, audio = AudioCodec.Opus) shouldBe Container.WebM
    pick(video = VideoCodec.Vp8, audio = AudioCodec.None) shouldBe Container.WebM
    pick(video = null, audio = AudioCodec.Vorbis) shouldBe Container.WebM
  }

  @Test
  fun `a codec mp4 carries picks mp4 even when webm carries it too`() {
    pick(video = VideoCodec.Vp9, audio = AudioCodec.Opus) shouldBe Container.Mp4
    pick(video = VideoCodec.Av1, audio = AudioCodec.Opus) shouldBe Container.Mp4
    pick(video = VideoCodec.H264, audio = AudioCodec.Aac) shouldBe Container.Mp4
    pick(video = null, audio = AudioCodec.Opus) shouldBe Container.Mp4
  }

  @Test
  fun `the video decides when no container carries both`() {
    pick(video = VideoCodec.H264, audio = AudioCodec.Vorbis) shouldBe Container.Mp4
    pick(video = VideoCodec.Vp8, audio = AudioCodec.Aac) shouldBe Container.WebM
  }

  @Test
  fun `a limit that refuses webm for hdr vp9 lands the export in mp4`() {
    val limited =
      ContainerSupport(ALL, ALL) { container, video, _, hdr ->
        "no".takeIf { container == Container.WebM && video == VideoCodec.Vp9 && hdr }
      }

    pickCarrying(limited, VideoCodec.Vp9, AudioCodec.Opus, hdr = true) shouldBe Container.Mp4
    pickCarrying(limited, VideoCodec.Vp9, AudioCodec.Opus, hdr = false) shouldBe Container.Mp4
    pickCarrying(limited, VideoCodec.Vp8, AudioCodec.Opus, hdr = true) shouldBe Container.WebM
  }

  @Test
  fun `an engine that cannot write webm picks mp4 for vp8`() {
    val appleShaped = ContainerSupport(setOf(Container.Mp4, Container.Mov), setOf(Container.Mp4, Container.Mov))

    pickCarrying(appleShaped, VideoCodec.Vp8, AudioCodec.Opus, hdr = false) shouldBe Container.Mp4
  }

  @Test
  fun `an engine that writes only webm still names it for h264 when nothing carries it`() {
    val webmOnly = ContainerSupport(setOf(Container.WebM), setOf(Container.WebM))

    pickCarrying(webmOnly, VideoCodec.H264, AudioCodec.Opus, hdr = false) shouldBe Container.WebM
  }

  @Test
  fun `a limit that leaves only a container that cannot carry the video falls to the first written`() {
    val noMp4 =
      ContainerSupport(setOf(Container.Mp4, Container.WebM), setOf(Container.Mp4, Container.WebM)) { c, _, _, _ ->
        "no".takeIf { c == Container.Mp4 }
      }

    pickCarrying(noMp4, VideoCodec.Hevc, AudioCodec.Aac, hdr = false) shouldBe Container.Mp4
  }

  @Test
  fun `a limit that refuses mp4 for hevc moves to mov`() {
    val limited =
      ContainerSupport(ALL, ALL) { container, video, _, _ ->
        "no".takeIf { container == Container.Mp4 && video == VideoCodec.Hevc }
      }

    pickCarrying(limited, VideoCodec.Hevc, AudioCodec.Aac, hdr = false) shouldBe Container.Mov
  }

  @Test
  fun `the walk follows the order and not the order the engine lists its containers`() {
    val reversed = ContainerSupport(linkedSetOf(Container.Mov, Container.WebM, Container.Mp4), ALL)

    pickCarrying(reversed, VideoCodec.H264, AudioCodec.Aac, hdr = false) shouldBe Container.Mp4
  }

  @Test
  fun `a pick reads through the carriage table`() {
    listOf(VideoCodec.H264, VideoCodec.Hevc, VideoCodec.Vp8, VideoCodec.Vp9, VideoCodec.Av1).forEach { video ->
      val picked = pick(video, AudioCodec.None)
      picked.carries(video) shouldBe true
    }
  }

  private fun pick(
    video: VideoCodec?,
    audio: AudioCodec,
  ): Container = pickCarrying(everything, video, audio, hdr = false)

  private companion object {
    val ALL: Set<Container> = setOf(Container.Mp4, Container.Mov, Container.WebM)
  }
}

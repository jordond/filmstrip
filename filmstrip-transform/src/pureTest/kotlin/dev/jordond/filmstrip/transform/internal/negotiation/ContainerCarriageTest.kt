package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Container
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class ContainerCarriageTest {
  private val named = VideoCodec.entries - setOf(VideoCodec.Auto, VideoCodec.MatchSource)
  private val audible = AudioCodec.entries - setOf(AudioCodec.Auto, AudioCodec.None)

  @Test
  fun `each container carries the video codecs it is specified to carry`() {
    val expected =
      mapOf(
        Container.Mp4 to setOf(VideoCodec.H264, VideoCodec.Hevc, VideoCodec.Vp9, VideoCodec.Av1),
        Container.Mov to setOf(VideoCodec.H264, VideoCodec.Hevc),
        Container.WebM to setOf(VideoCodec.Vp8, VideoCodec.Vp9, VideoCodec.Av1),
      )

    expected.forEach { (container, carried) ->
      named.forEach { codec -> withClue("$container $codec") { container.carries(codec) shouldBe (codec in carried) } }
    }
  }

  @Test
  fun `each container carries the audio codecs it is specified to carry`() {
    val expected =
      mapOf(
        Container.Mp4 to
          setOf(AudioCodec.Aac, AudioCodec.Alac, AudioCodec.Opus, AudioCodec.Mp3, AudioCodec.Flac),
        Container.Mov to setOf(AudioCodec.Aac, AudioCodec.Alac, AudioCodec.Mp3),
        Container.WebM to setOf(AudioCodec.Opus, AudioCodec.Vorbis),
      )

    expected.forEach { (container, carried) ->
      audible.forEach { codec ->
        withClue("$container $codec") { container.carries(codec) shouldBe (codec in carried) }
      }
    }
  }

  @Test
  fun `every container carries no audio`() {
    Container.Mp4.carries(AudioCodec.None) shouldBe true
    Container.Mov.carries(AudioCodec.None) shouldBe true
    Container.WebM.carries(AudioCodec.None) shouldBe true
  }

  @Test
  fun `only webm stores no rotation`() {
    Container.Mp4.storesRotation shouldBe true
    Container.Mov.storesRotation shouldBe true
    Container.WebM.storesRotation shouldBe false
  }

  @Test
  fun `the pick order puts mp4 first and mov last`() {
    CONTAINER_ORDER shouldBe listOf(Container.Mp4, Container.WebM, Container.Mov)
  }
}

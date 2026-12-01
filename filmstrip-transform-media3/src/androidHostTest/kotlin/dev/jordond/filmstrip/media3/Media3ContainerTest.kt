package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Container
import io.kotest.matchers.shouldBe
import kotlin.test.Test

/**
 * Pins media3's own container limit, which the shared planner refuses a MOV or WebM export against.
 */
class Media3ContainerTest {
  @Test
  fun `media3 writes and copies into mp4 alone`() {
    MEDIA3_CONTAINERS.writes shouldBe setOf(Container.Mp4)
    MEDIA3_CONTAINERS.copies shouldBe setOf(Container.Mp4)
    MEDIA3_CONTAINERS.pick(VideoCodec.Hevc, AudioCodec.Aac, true) shouldBe Container.Mp4
  }
}

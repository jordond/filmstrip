package dev.jordond.filmstrip.transform.internal.encode

import dev.jordond.filmstrip.codec.AudioCodec
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class AudioBlocksTest {
  @Test
  fun `aac is 1024 frames at any rate`() {
    audioBlockFrames(AudioCodec.Aac, 44_100) shouldBe 1_024
    audioBlockFrames(AudioCodec.Aac, 48_000) shouldBe 1_024
  }

  @Test
  fun `opus is twenty milliseconds at an opus rate`() {
    audioBlockFrames(AudioCodec.Opus, 48_000) shouldBe 960
    audioBlockFrames(AudioCodec.Opus, 24_000) shouldBe 480
    audioBlockFrames(AudioCodec.Opus, OPUS_SAMPLE_RATE) shouldBe 960
  }

  @Test
  fun `opus at any other rate has no block`() {
    audioBlockFrames(AudioCodec.Opus, 44_100) shouldBe null
  }

  @Test
  fun `a codec without a fixed block has none`() {
    for (codec in listOf(AudioCodec.Alac, AudioCodec.Mp3, AudioCodec.Flac, AudioCodec.Vorbis, AudioCodec.None)) {
      audioBlockFrames(codec, 48_000) shouldBe null
    }
  }

  @Test
  fun `opus encodes at 48 kilohertz`() {
    OPUS_SAMPLE_RATE shouldBe 48_000
  }
}

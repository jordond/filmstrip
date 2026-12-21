package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.ffmpeg.internal.preview.JAVA_SOUND_LINE_RATE
import dev.jordond.filmstrip.ffmpeg.internal.preview.PREVIEW_AUDIO_CHANNELS
import dev.jordond.filmstrip.player.internal.SINK_FORMAT
import dev.jordond.filmstrip.player.internal.SINK_FRAME_BYTES
import dev.jordond.filmstrip.player.internal.SINK_RATE
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class PreviewAudioFormatTest {
  @Test
  fun `the line plays the format ffmpeg writes`() {
    SINK_FORMAT.sampleRate shouldBe JAVA_SOUND_LINE_RATE.toFloat()
    SINK_FORMAT.channels shouldBe PREVIEW_AUDIO_CHANNELS
    SINK_FORMAT.sampleSizeInBits shouldBe 16
    SINK_FORMAT.isBigEndian shouldBe false
  }

  @Test
  fun `a frame of the line is the bytes ffmpeg writes for one sample time`() {
    SINK_RATE shouldBe JAVA_SOUND_LINE_RATE
    SINK_FRAME_BYTES shouldBe SINK_FORMAT.frameSize
  }
}

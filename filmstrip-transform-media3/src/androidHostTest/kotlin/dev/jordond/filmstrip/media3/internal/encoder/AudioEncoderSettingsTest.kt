package dev.jordond.filmstrip.media3.internal.encoder

import androidx.media3.transformer.AudioEncoderSettings
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoQuality
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.transform.internal.encode.resolveAudioBitrate
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class AudioEncoderSettingsTest {
  @Test
  fun `the encoder is asked for the plan's audio bitrate`() {
    val spec = ExportSpec(videoRate = VideoRate.Quality(VideoQuality.Medium))
    val planned = resolveAudioBitrate(spec, AudioCodec.Aac, AudioFormat(48_000, 2), null).shouldNotBeNull()

    audioEncoderSettings(planned).bitrate.toLong() shouldBe planned.bitsPerSecond
  }

  // media3 encodes the audio of any export whose audio settings differ from its defaults, so a copy has to keep them.
  @Test
  fun `a copy keeps media3's defaults`() {
    audioEncoderSettings(null) shouldBe AudioEncoderSettings.DEFAULT
    (audioEncoderSettings(Bitrate.kbps(96)) == AudioEncoderSettings.DEFAULT) shouldBe false
  }
}

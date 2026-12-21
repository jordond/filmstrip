package dev.jordond.filmstrip.media3.internal.encoder

import android.media.MediaCodecInfo
import androidx.media3.transformer.VideoEncoderSettings
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.export.VideoQuality
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.encode.keyFrameIntervalOf
import dev.jordond.filmstrip.transform.internal.encode.resolveVideoBitrate
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class VideoEncoderSettingsTest {
  @Test
  fun `the encoder is asked for the plan's bitrate`() {
    val planned = resolveVideoBitrate(VideoQuality.Medium, VideoCodec.Hevc, Size(1280, 720), FrameRate.of(60))

    videoEncoderSettings(planned, null).bitrate.toLong() shouldBe planned.bitsPerSecond
  }

  @Test
  fun `a rate past media3's Int bitrate is held at Int MAX_VALUE`() {
    videoEncoderSettings(Bitrate(Long.MAX_VALUE), null).bitrate shouldBe Int.MAX_VALUE
  }

  @Test
  fun `only vp9 is asked for a constant bitrate`() {
    VideoCodec.entries.filter { usesConstantBitrate(it) } shouldBe listOf(VideoCodec.Vp9)
  }

  @Test
  fun `a constant bitrate is passed to media3 as its mode and the default is not`() {
    val planned = Bitrate.mbps(2)

    videoEncoderSettings(planned, null, constantBitrate = true).bitrateMode shouldBe
      MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
    videoEncoderSettings(planned, null).bitrateMode shouldBe VideoEncoderSettings.DEFAULT.bitrateMode
  }

  @Test
  fun `a constant bitrate is kept when the plan names no bitrate and no key frame spacing`() {
    videoEncoderSettings(null, null, constantBitrate = true).bitrateMode shouldBe
      MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
  }

  @Test
  fun `a copy leaves media3's own settings alone`() {
    videoEncoderSettings(null, null) shouldBe VideoEncoderSettings.DEFAULT
  }

  @Test
  fun `the encoder is asked for the plan's key frame spacing in seconds of its rate`() {
    for ((interval, rate) in listOf(1.seconds to 30, 500.milliseconds to 25, 400.milliseconds to 24)) {
      val frames = keyFrameIntervalOf(ExportSpec(keyFrameInterval = interval), FrameRate.of(rate))
      val output =
        OutputFormat(
          Size(1280, 720),
          VideoCodec.H264,
          AudioCodec.None,
          null,
          FrameRate.of(rate),
          null,
          frames,
          null,
          Container.Mp4,
        )

      val seconds = keyFrameSecondsOf(output).shouldNotBeNull()

      (seconds * rate).roundToInt() shouldBe frames
      videoEncoderSettings(null, seconds).iFrameIntervalSeconds shouldBe seconds
    }
  }

  @Test
  fun `a plan with no key frame spacing asks for none`() {
    keyFrameSecondsOf(
      OutputFormat(
        Size(1280, 720),
        VideoCodec.H264,
        AudioCodec.None,
        null,
        FrameRate.of(30),
        null,
        keyFrameSpacing = null,
        audioBitrate = null,
        container = Container.Mp4,
      ),
    ).shouldBeNull()
  }
}

package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.composition.compositorOutputAttributes
import dev.jordond.filmstrip.avfoundation.internal.composition.compositorSourceAttributes
import dev.jordond.filmstrip.avfoundation.internal.still.stillSeedBufferAttributes
import dev.jordond.filmstrip.avfoundation.internal.stretchReaderSettings
import dev.jordond.filmstrip.avfoundation.internal.writer.audioWriterSettings
import dev.jordond.filmstrip.avfoundation.internal.writer.pcmReaderSettings
import dev.jordond.filmstrip.avfoundation.internal.writer.videoReaderSettings
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import platform.AVFAudio.AVAudioBitRateStrategy_Constant
import platform.AVFAudio.AVEncoderBitDepthHintKey
import platform.AVFAudio.AVEncoderBitRateKey
import platform.AVFAudio.AVEncoderBitRateStrategyKey
import kotlin.test.Test

class AvSettingsKeyTest {
  @Test
  fun `the video reader settings are keyed by strings`() {
    videoReaderSettings(encodesHdr = false).assertStringKeyed()
    videoReaderSettings(encodesHdr = true).assertStringKeyed()
  }

  @Test
  fun `the compositor's buffer attributes are keyed by strings`() {
    compositorSourceAttributes().assertStringKeyed()
    compositorOutputAttributes().assertStringKeyed()
  }

  @Test
  fun `the still seed's buffer attributes are keyed by strings`() {
    stillSeedBufferAttributes().assertStringKeyed()
  }

  @Test
  fun `the audio settings are keyed by strings`() {
    listOf(AudioCodec.Aac, AudioCodec.Alac, AudioCodec.Opus, AudioCodec.Flac).forEach { codec ->
      audioWriterSettings(output(codec))?.assertStringKeyed()
    }
    pcmReaderSettings(output(AudioCodec.Aac)).assertStringKeyed()
    stretchReaderSettings(sampleRate = 48_000, channels = 2).assertStringKeyed()
  }

  @Test
  fun `the lossless settings hold no bitrate and only ALAC a bit depth`() {
    listOf(AudioCodec.Alac, AudioCodec.Flac).forEach { codec ->
      val settings = checkNotNull(audioWriterSettings(output(codec)))
      settings.keys.shouldNotContain(AVEncoderBitRateKey)
      settings.keys.shouldNotContain(AVEncoderBitRateStrategyKey)
    }
    checkNotNull(audioWriterSettings(output(AudioCodec.Alac))).keys.shouldContain(AVEncoderBitDepthHintKey)
    checkNotNull(audioWriterSettings(output(AudioCodec.Flac))).keys.shouldNotContain(AVEncoderBitDepthHintKey)
  }

  @Test
  fun `the Opus settings ask for the plan's bitrate`() {
    val settings = checkNotNull(audioWriterSettings(output(AudioCodec.Opus)))
    settings[AVEncoderBitRateKey] shouldBe 192_000L
    settings[AVEncoderBitRateStrategyKey] shouldBe AVAudioBitRateStrategy_Constant
  }

  @Test
  fun `a codec with no AudioToolbox encoder is named`() {
    shouldThrow<IllegalStateException> { audioWriterSettings(output(AudioCodec.Vorbis)) }
      .message
      .shouldNotBeNull()
      .shouldContain("Vorbis")
  }

  private fun Map<Any?, Any?>.assertStringKeyed() {
    withClue("an empty dictionary proves nothing") { isNotEmpty().shouldBeTrue() }
    keys.forEach { key ->
      withClue("$key is a ${key?.let { it::class.simpleName }}, not a string") { (key is String).shouldBeTrue() }
    }
  }

  private fun output(audio: AudioCodec) =
    OutputFormat(
      size = Size(1280, 720),
      videoCodec = VideoCodec.Hevc,
      audioCodec = audio,
      bitrate = null,
      frameRate = FrameRate.of(30),
      audioFormat = AudioFormat(sampleRate = 48_000, channelCount = 2),
      keyFrameSpacing = null,
      audioBitrate = Bitrate.kbps(192),
      container = Container.Mp4,
    )
}

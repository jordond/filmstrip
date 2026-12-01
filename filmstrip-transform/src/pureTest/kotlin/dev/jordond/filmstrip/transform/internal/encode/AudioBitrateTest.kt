package dev.jordond.filmstrip.transform.internal.encode

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoQuality
import dev.jordond.filmstrip.export.VideoRate
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class AudioBitrateTest {
  @Test
  fun stereoAacAtEachTierIsTwiceItsRateAChannel() {
    val kbps = VideoQuality.entries.map { resolve(tier(it), AudioCodec.Aac, 2)?.bitsPerSecond }

    kbps shouldBe listOf(64_000L, 96_000L, 128_000L, 192_000L, 256_000L)
  }

  @Test
  fun surroundAacAtEachTierIsSixTimesItsRateAChannel() {
    val kbps = VideoQuality.entries.map { resolve(tier(it), AudioCodec.Aac, 6)?.bitsPerSecond }

    kbps shouldBe listOf(192_000L, 288_000L, 384_000L, 576_000L, 768_000L)
  }

  @Test
  fun mediumAacOnThreeChannelsScalesThePerChannelRate() {
    resolve(tier(VideoQuality.Medium), AudioCodec.Aac, 3) shouldBe Bitrate.kbps(192)
  }

  @Test
  fun lowOpusOnThreeChannelsScalesThePerChannelRate() {
    resolve(tier(VideoQuality.Low), AudioCodec.Opus, 3) shouldBe Bitrate.kbps(72)
  }

  @Test
  fun autoAndFixedReadAsTheDefaultTier() {
    val default = resolve(tier(DEFAULT_QUALITY), AudioCodec.Aac, 2)

    resolve(ExportSpec(), AudioCodec.Aac, 2) shouldBe default
    resolve(ExportSpec(videoRate = VideoRate.Fixed(Bitrate.mbps(3))), AudioCodec.Aac, 2) shouldBe default
  }

  @Test
  fun anAskedRateIsUsedAsGiven() {
    resolve(ExportSpec(audioBitrate = Bitrate.kbps(96)), AudioCodec.Aac, 2) shouldBe Bitrate.kbps(96)
    resolve(ExportSpec(audioBitrate = Bitrate.kbps(256)), AudioCodec.Aac, 2) shouldBe Bitrate.kbps(256)
  }

  // AAC is held to 32 to 160 kbps a channel, the range AudioToolbox, ffmpeg and MediaCodec all take.
  @Test
  fun aacIsHeldToItsRangeAtBothEnds() {
    resolve(ExportSpec(audioBitrate = Bitrate.kbps(8)), AudioCodec.Aac, 2) shouldBe Bitrate.kbps(64)
    resolve(ExportSpec(audioBitrate = Bitrate.kbps(500)), AudioCodec.Aac, 2) shouldBe Bitrate.kbps(320)
  }

  // Opus is held to 6 to 255 kbps a channel, the range libopus documents.
  @Test
  fun opusIsHeldToItsRangeAtBothEnds() {
    resolve(ExportSpec(audioBitrate = Bitrate.kbps(1)), AudioCodec.Opus, 1) shouldBe Bitrate.kbps(6)
    resolve(ExportSpec(audioBitrate = Bitrate.kbps(600)), AudioCodec.Opus, 2) shouldBe Bitrate.kbps(510)
  }

  @Test
  fun matchSourceKeepsTheSourceRate() {
    val spec = ExportSpec(videoCodec = VideoCodec.MatchSource)

    resolveAudioBitrate(spec, AudioCodec.Aac, AudioFormat(48_000, 2), Bitrate.kbps(128)) shouldBe Bitrate.kbps(128)
  }

  @Test
  fun matchSourceWithNoSourceRateTakesTheTier() {
    val spec = ExportSpec(videoCodec = VideoCodec.MatchSource)

    resolveAudioBitrate(spec, AudioCodec.Aac, AudioFormat(48_000, 2), null) shouldBe
      resolve(ExportSpec(), AudioCodec.Aac, 2)
  }

  @Test
  fun aSourceRateIsIgnoredOffMatchSource() {
    resolveAudioBitrate(ExportSpec(), AudioCodec.Aac, AudioFormat(48_000, 2), Bitrate.kbps(128)) shouldBe
      resolve(ExportSpec(), AudioCodec.Aac, 2)
  }

  @Test
  fun alacTakesNoBitrate() {
    resolve(ExportSpec(audioBitrate = Bitrate.kbps(256)), AudioCodec.Alac, 2).shouldBeNull()
  }

  private fun tier(quality: VideoQuality) = ExportSpec(videoRate = VideoRate.Quality(quality))

  private fun resolve(
    spec: ExportSpec,
    codec: AudioCodec,
    channels: Int,
  ): Bitrate? = resolveAudioBitrate(spec, codec, AudioFormat(48_000, channels), null)
}

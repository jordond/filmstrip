package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.writer.audioCodecOf
import dev.jordond.filmstrip.avfoundation.internal.writer.avEncoderCapabilities
import dev.jordond.filmstrip.avfoundation.internal.writer.encodeFormatIds
import dev.jordond.filmstrip.codec.AudioCodec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlin.test.Test

@OptIn(ExperimentalForeignApi::class)
class AudioEncodeProbeTest {
  private val audio = avEncoderCapabilities().audio

  @Test
  fun `the capabilities are the encoders AudioToolbox lists with AAC first`() {
    val listed = encodeFormatIds().mapNotNull(::audioCodecOf).toSet()
    audio.map { it.codec }.toSet() shouldBe listed
    audio.first().codec shouldBe AudioCodec.Aac
    audio.map { it.codec }.shouldContainExactly(ORDER.filter { it in listed })
  }

  @Test
  fun `MP3 and Vorbis are not offered`() {
    audio.map { it.codec }.shouldNotContain(AudioCodec.Vorbis)
    encodeFormatIds().mapNotNull(::audioCodecOf).shouldNotContain(AudioCodec.Vorbis)
  }

  @Test
  fun `AAC keeps its two rates and Opus holds only its own`() {
    audio.first { it.codec == AudioCodec.Aac }.sampleRates shouldBe listOf(44_100, 48_000)
    val opus = audio.first { it.codec == AudioCodec.Opus }
    opus.sampleRates.shouldContain(48_000)
    opus.sampleRates.shouldNotContain(44_100)
  }

  private companion object {
    val ORDER = listOf(AudioCodec.Aac, AudioCodec.Alac, AudioCodec.Opus, AudioCodec.Flac)
  }
}

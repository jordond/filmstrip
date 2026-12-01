package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.probe.DISCONTINUOUS_FORMATS
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseSourceStart
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

class SourceStartTest {
  @Test
  fun `reads the format's start and each stream's`() {
    val start = parseSourceStart(probe(MOVIE, format = "0.000000", video = "0.000000", audio = listOf("0.021333")))!!

    start.format shouldBe Duration.ZERO
    start.video shouldBe Duration.ZERO
    start.audio.map { it.start } shouldBe listOf(21_333.microseconds)
    start.audio.single().index shouldBe 1
  }

  @Test
  fun `a continuous format starts at the format's start whatever is read`() {
    val start = parseSourceStart(probe(MOVIE, format = "0.000000", video = "0.066667", audio = listOf("0.000000")))!!

    start.video shouldNotBe start.format
    start.effectiveStart(readsVideo = true, audioOrdinal = null) shouldBe start.format
    start.effectiveStart(readsVideo = true, audioOrdinal = 0) shouldBe start.format
    start.effectiveStart(readsVideo = false, audioOrdinal = 0) shouldBe start.format
  }

  @Test
  fun `a Matroska with a negative start keeps it`() {
    val start =
      parseSourceStart(probe("matroska,webm", format = "-0.007000", video = "0.000000", audio = listOf("-0.007000")))!!

    start.format shouldBe (-7_000).microseconds
    start.effectiveStart(readsVideo = true, audioOrdinal = null) shouldBe start.format
    start.effectiveStart(readsVideo = true, audioOrdinal = 0) shouldBe start.format
  }

  @Test
  fun `a transport stream with audio ahead of the picture starts at the earliest stream read`() {
    val start =
      parseSourceStart(probe(TRANSPORT, format = "1.400000", video = "1.421333", audio = listOf("1.400000")))!!
    val video = start.video!!
    val audio = start.audio.single().start!!

    audio shouldBeLessThan video
    start.effectiveStart(readsVideo = true, audioOrdinal = null) shouldBe video
    start.effectiveStart(readsVideo = true, audioOrdinal = 0) shouldBe audio
    start.effectiveStart(readsVideo = false, audioOrdinal = 0) shouldBe audio
  }

  @Test
  fun `a transport stream with the picture ahead starts at the picture until only audio is read`() {
    val start =
      parseSourceStart(probe(TRANSPORT, format = "1.400000", video = "1.400000", audio = listOf("1.679000")))!!
    val video = start.video!!
    val audio = start.audio.single().start!!

    video shouldBeLessThan audio
    start.effectiveStart(readsVideo = true, audioOrdinal = null) shouldBe video
    start.effectiveStart(readsVideo = true, audioOrdinal = 0) shouldBe video
    start.effectiveStart(readsVideo = false, audioOrdinal = 0) shouldBe audio
  }

  @Test
  fun `only the audio track that is read counts`() {
    val start =
      parseSourceStart(
        probe(TRANSPORT, format = "1.000000", video = "1.300000", audio = listOf("1.000000", "1.200000", "1.500000")),
      )!!

    start.effectiveStart(readsVideo = true, audioOrdinal = 1) shouldBe start.audio[1].start
    start.effectiveStart(readsVideo = true, audioOrdinal = 2) shouldBe start.video
    start.effectiveStart(readsVideo = false, audioOrdinal = 2) shouldBe start.audio[2].start
  }

  // A packet's timestamp names the sample it opens on only when the clock ticks at least once a sample.
  @Test
  fun `an audio clock counts every sample when it ticks at least once a sample`() {
    fun counts(
      timeBase: String,
      sampleRate: String,
    ): Boolean =
      parseSourceStart(probe(MOVIE, "0", "0", listOf("0"), timeBase = timeBase, sampleRate = sampleRate))!!
        .audio
        .single()
        .countsEverySample

    counts("1/44100", "44100") shouldBe true
    counts("1/90000", "48000") shouldBe true
    counts("1/1000", "44100") shouldBe false
    counts("1/1000", "48000") shouldBe false
    counts("1/22050", "44100") shouldBe false
    counts("N/A", "44100") shouldBe false
    counts("1/44100", "0") shouldBe false
  }

  // ffmpeg leaves an input whose streams name no start where the format put it.
  @Test
  fun `a discontinuous format whose read streams name no start falls back to the format's`() {
    val start = parseSourceStart(probe(TRANSPORT, format = "1.400000", video = "N/A", audio = listOf("N/A")))!!

    start.video shouldBe null
    start.effectiveStart(readsVideo = true, audioOrdinal = 0) shouldBe start.format
  }

  @Test
  fun `a format that names no start reads as zero`() {
    val start = parseSourceStart(probe(MOVIE, format = "N/A", video = "N/A", audio = emptyList()))!!

    start.format shouldBe Duration.ZERO
    start.effectiveStart(readsVideo = true, audioOrdinal = null) shouldBe Duration.ZERO
  }

  @Test
  fun `output with no format section reads as nothing`() {
    parseSourceStart("[STREAM]\ncodec_type=video\nstart_time=0.000000\n[/STREAM]") shouldBe null
  }

  // ffprobe prints every name a demuxer answers to, comma separated.
  @Test
  fun `names the formats ffmpeg flags as discontinuous`() {
    DISCONTINUOUS_FORMATS shouldContain TRANSPORT
    DISCONTINUOUS_FORMATS shouldContain "ogg"
    DISCONTINUOUS_FORMATS shouldNotContain "flv"
    DISCONTINUOUS_FORMATS shouldNotContain "matroska"

    parseSourceStart(probe(MOVIE, format = "0", video = "0", audio = emptyList()))!!.isDiscontinuous shouldBe false
    parseSourceStart(probe("matroska,webm", format = "0", video = "0", audio = emptyList()))!!
      .isDiscontinuous shouldBe false
    parseSourceStart(probe(TRANSPORT, format = "0", video = "0", audio = emptyList()))!!.isDiscontinuous shouldBe true
  }

  private companion object {
    const val MOVIE = "mov,mp4,m4a,3gp,3g2,mj2"
    const val TRANSPORT = "mpegts"

    fun probe(
      formatName: String,
      format: String,
      video: String,
      audio: List<String>,
      timeBase: String = "1/44100",
      sampleRate: String = "44100",
    ): String =
      buildString {
        append("[STREAM]\nindex=0\ncodec_type=video\nstart_time=$video\n[/STREAM]\n")
        audio.forEachIndexed { index, start ->
          append("[STREAM]\nindex=${index + 1}\ncodec_type=audio\nsample_rate=$sampleRate\n")
          append("time_base=$timeBase\nstart_time=$start\n[/STREAM]\n")
        }
        append("[FORMAT]\nformat_name=$formatName\nstart_time=$format\n[/FORMAT]")
      }
  }
}

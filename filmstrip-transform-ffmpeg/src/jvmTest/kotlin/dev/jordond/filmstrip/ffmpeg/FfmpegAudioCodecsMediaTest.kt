package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.fileExtension
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test

class FfmpegAudioCodecsMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `writes MP3 into mp4 and mov near the planned bitrate`() =
    runTest(timeout = TIMEOUT) {
      for (container in listOf(Container.Mp4, Container.Mov)) {
        assertAudioExport(AudioCodec.Mp3, container, "mp3", Bitrate.kbps(192))
      }
    }

  @Test
  fun `writes FLAC into mp4`() =
    runTest(timeout = TIMEOUT) { assertAudioExport(AudioCodec.Flac, Container.Mp4, "flac", null) }

  @Test
  fun `writes Vorbis into webm at 64 kbps since libvorbis undershoots a stereo noise ask above that`() =
    runTest(timeout = TIMEOUT) { assertAudioExport(AudioCodec.Vorbis, Container.WebM, "vorbis", Bitrate.kbps(64)) }

  @Test
  fun `MP3 asked on a six channel source writes two and reports it`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available() || !carries(AudioCodec.Mp3)) return@runTest
      val source = surroundClip()
      val output = File.createTempFile("filmstrip-mp3-surround", ".mp4").also { it.delete() }
      val composition = compositionOf { clip(MediaSource.ofPath(source.absolutePath)) }

      val plan = fixture.plannedRun(composition, ExportSpec(audioCodec = AudioCodec.Mp3))
      plan.output.audioFormat
        .shouldNotBeNull()
        .channelCount shouldBe 2
      fixture.exported(plan, output)

      probeField(output.absolutePath, "channels", streams = "a") shouldBe "2"
      output.delete()
      source.delete()
    }

  private suspend fun assertAudioExport(
    codec: AudioCodec,
    container: Container,
    probeName: String,
    asked: Bitrate?,
  ) {
    if (!fixture.available() || !carries(codec)) return
    val source = noiseClip()
    val output =
      File
        .createTempFile(
          "filmstrip-audio-$probeName",
          ".${container.fileExtension()}",
        ).also { it.delete() }
    val composition = compositionOf { clip(MediaSource.ofPath(source.absolutePath)) }

    val plan =
      fixture.plannedRun(composition, ExportSpec(audioCodec = codec, container = container, audioBitrate = asked))
    plan.output.audioCodec shouldBe codec
    plan.output.container shouldBe container
    fixture.exported(plan, output)

    probeField(output.absolutePath, "codec_name", streams = "a") shouldBe probeName
    plan.output.audioBitrate?.let { planned ->
      val measured = audioBitsPerSecond(output)
      withClue("measured $measured bps against a planned ${planned.bitsPerSecond}") {
        measured.toDouble() shouldBe (planned.bitsPerSecond.toDouble() plusOrMinus planned.bitsPerSecond * TOLERANCE)
      }
    }
    output.delete()
    source.delete()
  }

  private fun audioBitsPerSecond(file: File): Long {
    val bytes =
      probeEntries(file.absolutePath, "packet=size", streams = "a")
        .lines()
        .filter { it.isNotBlank() }
        .sumOf { it.substringBefore(',').trim().toLong() }
    val seconds = probeEntries(file.absolutePath, "format=duration", streams = "a").toDouble()
    return (bytes * BITS_PER_BYTE / seconds).toLong()
  }

  private suspend fun carries(codec: AudioCodec): Boolean =
    fixture.filmstrip
      .capabilities()
      .shouldBeInstanceOf<CapabilitiesResult.Success>()
      .capabilities.audio
      .any { it.codec == codec }

  private fun surroundClip(): File {
    val clip = File.createTempFile("filmstrip-surround", ".mp4").also { it.delete() }
    ProcessBuilder(
      hostFfmpeg,
      "-y",
      "-v",
      "error",
      "-f",
      "lavfi",
      "-i",
      "color=c=gray:s=320x240:r=30:d=2",
      "-f",
      "lavfi",
      "-i",
      "anoisesrc=d=2:c=pink:r=48000",
      "-af",
      "pan=5.1|FL=c0|FR=c0|FC=c0|LFE=c0|BL=c0|BR=c0",
      "-c:v",
      "libx264",
      "-c:a",
      "aac",
      "-b:a",
      "384k",
      clip.path,
    ).inheritIO().start().waitFor() shouldBe 0
    return clip
  }

  private companion object {
    const val TOLERANCE = 0.15
    const val BITS_PER_BYTE = 8
  }
}

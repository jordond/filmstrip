package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.ffmpeg.support.hostFfprobe
import dev.jordond.filmstrip.media.remux.remuxToMp4
import dev.jordond.filmstrip.test.RemuxFixture
import dev.jordond.filmstrip.test.RemuxFixtures
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import java.io.File
import kotlin.math.abs
import kotlin.test.Test

private const val ENTRIES =
  "packet=stream_index,pts_time,size,flags:stream=index,codec_name,codec_type:stream_disposition=default" +
    ":stream_tags=language:format=start_time"

private const val TIME_TOLERANCE = 0.0015
private const val ADTS_HEADER = 7
private const val ANNEX_B_SLACK = 16

private class ProbedStream(
  val index: Int,
  val codec: String,
  val isVideo: Boolean,
  val isDefault: Boolean,
  val language: String?,
)

private class ProbedPacket(
  val stream: Int,
  val time: Double,
  val size: Long,
  val isKey: Boolean,
)

private class Probed(
  val start: Double,
  val streams: List<ProbedStream>,
  val packets: List<ProbedPacket>,
)

private fun probed(file: File): Probed {
  val process =
    ProcessBuilder(
      hostFfprobe,
      "-v",
      "error",
      "-of",
      "flat",
      "-show_entries",
      ENTRIES,
      file.path,
    ).start()
  val text = process.inputReader().readText()
  check(process.waitFor() == 0) { "ffprobe failed on ${file.path}" }
  val fields = HashMap<String, String>()
  text.lineSequence().forEach { line ->
    val split = line.indexOf('=')
    if (split > 0) fields[line.substring(0, split)] = line.substring(split + 1).trim('"')
  }

  fun indices(prefix: String) =
    fields.keys
      .filter { it.startsWith(prefix) }
      .map { it.removePrefix(prefix).substringBefore('.').toInt() }
      .toSortedSet()
  val streams =
    indices("streams.stream.").map {
      val key = "streams.stream.$it"
      ProbedStream(
        it,
        fields.getValue("$key.codec_name"),
        fields.getValue("$key.codec_type") == "video",
        fields["$key.disposition.default"] == "1",
        fields["$key.tags.language"],
      )
    }
  val packets =
    indices("packets.packet.").map {
      val key = "packets.packet.$it"
      ProbedPacket(
        fields.getValue("$key.stream_index").toInt(),
        fields.getValue("$key.pts_time").toDouble(),
        fields.getValue("$key.size").toLong(),
        fields.getValue("$key.flags").startsWith("K"),
      )
    }
  return Probed(fields.getValue("format.start_time").toDouble(), streams, packets)
}

@OptIn(InternalFilmstripApi::class)
private suspend fun remuxed(source: File): File {
  val out = File.createTempFile("filmstrip-remux", ".mp4").apply { deleteOnExit() }
  val sink = out.outputStream().asSink().buffered()
  remuxToMp4({ source.inputStream().asSource().buffered() }, sink)
  sink.close()
  return out
}

private fun fixtureFile(name: String): File = File(checkNotNull(System.getProperty("filmstrip.fixtures")), name)

private fun originOf(probed: Probed): Double {
  val video = probed.streams.single { it.isVideo }.index
  return probed.packets.filter { it.stream == video }.minOf { it.time }
}

class RemuxFfprobeMediaTest {
  private fun check(
    fixture: RemuxFixture,
    exactSizes: Boolean,
  ) = runTest {
    val source = fixtureFile(fixture.fileName)
    val before = probed(source)
    val after = probed(remuxed(source))
    withClue(fixture.fileName) {
      after.streams.size shouldBe before.streams.size
      val beforeOrigin = originOf(before)
      val afterOrigin = originOf(after)
      val sourceAudio = before.streams.filterNot { it.isVideo }
      before.streams.forEach { expected ->
        val targetIndex = if (expected.isVideo) after.streams.size - 1 else sourceAudio.indexOf(expected)
        val target = after.streams[targetIndex]
        withClue("${expected.codec} ${expected.index}") {
          if (expected.codec != "vorbis") target.codec shouldBe expected.codec
          (target.language ?: "und") shouldBe (expected.language ?: "und")
          if (!expected.isVideo && !fixture.fileName.endsWith(".ts")) target.isDefault shouldBe expected.isDefault
          val sent = before.packets.filter { it.stream == expected.index }
          val got = after.packets.filter { it.stream == targetIndex }
          got shouldHaveSize sent.size
          sent.zip(got).forEachIndexed { at, (a, b) ->
            withClue("packet $at") {
              (b.time - afterOrigin) shouldBe ((a.time - beforeOrigin) plusOrMinus TIME_TOLERANCE)
              b.isKey shouldBe a.isKey
              when {
                exactSizes -> b.size shouldBe a.size
                expected.codec == "aac" -> b.size shouldBe a.size - ADTS_HEADER
                else -> (abs(b.size - a.size) <= ANNEX_B_SLACK) shouldBe true
              }
            }
          }
        }
      }
    }
  }

  @Test
  fun `a matroska file with three audio tracks reads back packet for packet`() =
    check(RemuxFixtures.ThreeAudioMatroska, true)

  @Test
  fun `hevc with opus reads back packet for packet`() = check(RemuxFixtures.HevcOpusMatroska, true)

  @Test
  fun `h264 with flac reads back packet for packet`() = check(RemuxFixtures.H264FlacMatroska, true)

  @Test
  fun `vp9 with opus in webm reads back packet for packet`() = check(RemuxFixtures.Vp9OpusWebm, true)

  @Test
  fun `a matroska file with vorbis keeps both tracks and their places`() = check(RemuxFixtures.VorbisAacMatroska, true)

  @Test
  fun `a transport stream with three audio tracks keeps times and keys`() = check(RemuxFixtures.ThreeAudioTs, false)

  @Test
  fun `a transport stream with b frames keeps times and keys`() = check(RemuxFixtures.NtscBframesTs, false)
}

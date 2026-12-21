package dev.jordond.filmstrip.media.remux

import dev.jordond.filmstrip.media.movieAudioTrackIdsOf
import dev.jordond.filmstrip.media.trackHeadersOf
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlinx.io.Buffer
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import kotlin.test.Test

class RemuxRoundTripTest {
  private val videoCodecs = setOf("h264", "hevc", "vp9")

  private fun remux(name: String): Mp4 {
    val out = Buffer()
    runBlocking { remuxToMp4({ fixtureFile(name).inputStream().asSource().buffered() }, out) }
    return Mp4(out.readByteArray())
  }

  private fun headersOf(file: Mp4) =
    runBlocking {
      checkNotNull(
        trackHeadersOf(file.bytes.size.toLong()) { start, count ->
          file.bytes.copyOfRange(start.toInt(), minOf(file.bytes.size, start.toInt() + count))
        },
      )
    }

  @Test
  fun `ids defaults and languages follow the oracle`() {
    listOf("three_audio_matroska.mkv", "three_audio_ts.ts").forEach { name ->
      val oracle = oracleOf(name)
      val headers = headersOf(remux(name))
      val audio = oracle.streams.filter { it.codec !in videoCodecs }
      val sound = headers.filter { it.isSound }
      sound.map { it.id } shouldContainExactly List(audio.size) { it + 1L }
      sound.map { it.language } shouldContainExactly audio.map { it.language }
      if (name.endsWith(".mkv")) sound.map { it.isEnabled } shouldContainExactly audio.map { it.isDefault }
      headers.last().isVideo shouldBe true
      headers.last().isEnabled shouldBe true
    }
  }

  @Test
  fun `each track starts where the oracle says`() {
    listOf("three_audio_matroska.mkv", "three_audio_ts.ts", "ntsc_bframes_ts.ts").forEach { name ->
      val oracle = oracleOf(name)
      val file = remux(name)
      val audio = oracle.streams.filter { it.codec !in videoCodecs }
      val video = oracle.streams.first { it.codec in videoCodecs }
      val expected = audio + video
      file.traks.zip(expected).forEach { (trak, stream) ->
        val edits = file.edits(trak)
        val gap = if (edits.size == 2) edits[0].first.toDouble() / file.timescale(trak) else 0.0
        gap shouldBe ((stream.startTime - oracle.formatStart) plusOrMinus 0.0011)
      }
    }
  }

  @Test
  fun `the Matroska video samples equal the mp4 they were cut from`() {
    val ours = remux("three_audio_matroska.mkv")
    val theirs = Mp4(fixtureFile("three_audio.mp4").readBytes())
    val ourVideo = ours.traks.single { ours.handler(it) == "vide" }
    val theirVideo = theirs.traks.single { theirs.handler(it) == "vide" }
    ours.samples(ourVideo).map { it.toList() } shouldContainExactly theirs.samples(theirVideo).map { it.toList() }
  }

  @Test
  fun `audio place counted ids match the ids the file gives`() {
    val file = remux("three_audio_matroska.mkv")
    val ids =
      runBlocking {
        movieAudioTrackIdsOf(file.bytes.size.toLong(), { s, c ->
          file.bytes.copyOfRange(
            s.toInt(),
            minOf(
              file.bytes.size,
              s.toInt() + c,
            ),
          )
        }, 3)
      }
    ids.size shouldBe 3
  }
}

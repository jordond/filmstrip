package dev.jordond.filmstrip.media.remux

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlin.test.Test

class MatroskaFixtureTest {
  private val fixtures =
    listOf(
      "three_audio_matroska.mkv",
      "hevc_opus_matroska.mkv",
      "h264_flac_matroska.mkv",
      "vp9_opus_webm.webm",
      "vorbis_aac_matroska.mkv",
    )

  private val codecNames =
    mapOf(
      "V_MPEG4/ISO/AVC" to "h264",
      "V_MPEGH/ISO/HEVC" to "hevc",
      "V_VP9" to "vp9",
      "A_AAC" to "aac",
      "A_OPUS" to "opus",
      "A_FLAC" to "flac",
      "A_VORBIS" to "vorbis",
    )

  private fun demux(name: String): CollectedRemux =
    CollectedRemux(false).also {
      runBlocking {
        fixtureFile(name).inputStream().asSource().buffered().use { source ->
          demuxMatroska(source, it, false)
        }
      }
    }

  @Test
  fun `packets equal the ffprobe oracle`() {
    fixtures.forEach { name ->
      val oracle = oracleOf(name)
      val result = demux(name)
      result.packets.size shouldBe oracle.packets.size
      result.packets.indices.forEach { i ->
        val ours = result.packets[i]
        val theirs = oracle.packets[i]
        "$name $i ${ours.track} ${ours.pts} ${ours.size} ${ours.isKey}" shouldBe
          "$name $i ${theirs.stream} ${theirs.pts} ${theirs.size} ${theirs.isKey}"
      }
    }
  }

  @Test
  fun `tracks equal the oracle streams`() {
    fixtures.forEach { name ->
      val oracle = oracleOf(name)
      val tracks = demux(name).tracks
      tracks.map { codecNames[it.codecId] } shouldContainExactly oracle.streams.map { it.codec }
      tracks.map { it.isDefault } shouldContainExactly oracle.streams.map { it.isDefault }
      tracks.map { it.language } shouldContainExactly oracle.streams.map { it.language }
    }
  }

  @Test
  fun `the payload pass delivers the same bytes the table pass counted`() {
    val result =
      CollectedRemux(true).also {
        runBlocking {
          fixtureFile("three_audio_matroska.mkv").inputStream().asSource().buffered().use { s ->
            demuxMatroska(s, it, true)
          }
        }
      }
    result.payloads.map { it!!.size.toLong() } shouldContainExactly result.packets.map { it.size }
    result.packets.size shouldBe oracleOf("three_audio_matroska.mkv").packets.size
  }
}

package dev.jordond.filmstrip.media.remux

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlinx.io.Buffer
import kotlin.math.abs
import kotlin.test.Test

class TransportStreamFixtureTest {
  private val ticksPerSecond = 90_000L

  private fun read(bytes: ByteArray): CollectedRemux =
    runBlocking {
      val tracks = probeTransportStream(Buffer().also { it.write(bytes) })
      CollectedRemux(false).also { demuxTransportStream(Buffer().also { b -> b.write(bytes) }, tracks, it, false) }
    }

  private fun fixture(name: String): ByteArray = fixtureFile(name).readBytes()

  private fun shiftSecondHalf(
    data: ByteArray,
    shift: Long,
  ): ByteArray {
    val out = data.copyOf()
    val count = out.size / 188
    for (i in count / 2 until count) {
      val o = i * 188
      if (out[o + 1].toInt() and 0x40 == 0) continue
      val control = (out[o + 3].toInt() shr 4) and 3
      var p = o + 4
      if (control and 2 != 0) p += 1 + (out[p].toInt() and 0xFF)
      if (control and 1 == 0 || out[p].toInt() != 0 || out[p + 1].toInt() != 0 || out[p + 2].toInt() != 1) continue
      val flags = (out[p + 7].toInt() and 0xFF) shr 6
      if (flags >= 2) put(out, p + 9, (get(out, p + 9) - shift) and ((1L shl 33) - 1), if (flags == 3) 3 else 2)
      if (flags == 3) put(out, p + 14, (get(out, p + 14) - shift) and ((1L shl 33) - 1), 1)
    }
    return out
  }

  private fun get(
    b: ByteArray,
    o: Int,
  ): Long {
    fun v(i: Int) = b[o + i].toLong() and 0xFF
    return (((v(0) shr 1) and 7) shl 30) or (v(1) shl 22) or ((v(2) shr 1) shl 15) or (v(3) shl 7) or (v(4) shr 1)
  }

  private fun put(
    b: ByteArray,
    o: Int,
    value: Long,
    marker: Int,
  ) {
    b[o] = ((marker shl 4) or (((value shr 30) and 7).toInt() shl 1) or 1).toByte()
    b[o + 1] = ((value shr 22) and 0xFF).toByte()
    b[o + 2] = ((((value shr 15) and 0x7F).toInt() shl 1) or 1).toByte()
    b[o + 3] = ((value shr 7) and 0xFF).toByte()
    b[o + 4] = (((value and 0x7F).toInt() shl 1) or 1).toByte()
  }

  @Test
  fun `packets equal the ffprobe oracle`() {
    listOf("three_audio_ts.ts", "ntsc_bframes_ts.ts").forEach { name ->
      val oracle = oracleOf(name)
      val result = read(fixture(name))
      result.tracks.map { it.language } shouldContainExactly oracle.streams.map { it.language }
      result.packets.size shouldBe oracle.packets.size
      result.tracks.indices.forEach { track ->
        val ours = result.packets.filter { it.track == track }
        val theirs = oracle.packets.filter { it.stream == track }
        ours.size shouldBe theirs.size
        ours.indices.forEach { i ->
          "$name $track $i ${ours[i].pts} ${ours[i].dts} ${ours[i].isKey}" shouldBe
            "$name $track $i ${theirs[i].pts} ${theirs[i].dts} ${theirs[i].isKey}"
          val expected = if (result.tracks[track].kind == RemuxKind.Audio) ours[i].size + 7 else ours[i].size
          (abs(expected - theirs[i].size) <= 16) shouldBe true
        }
      }
    }
  }

  @Test
  fun `a splice of twenty seconds follows the last timestamp like ffmpeg copy`() {
    val oracle = oracleOf("ts_splice.copy.json")
    val result = read(shiftSecondHalf(fixture("three_audio_ts.ts"), 20 * ticksPerSecond))
    result.packets.size shouldBe oracle.packets.size
    val rates = longArrayOf(90_000, 48_000, 48_000, 48_000)
    result.tracks.indices.forEach { track ->
      val ours = result.packets.filter { it.track == track }
      val theirs = oracle.packets.filter { it.stream == track }
      ours.indices.forEach { i ->
        val ourSeconds = (ours[i].pts - ours[0].pts).toDouble() / ticksPerSecond
        val theirSeconds = (theirs[i].pts - theirs[0].pts).toDouble() / rates[track]
        (abs(ourSeconds - theirSeconds) < 0.001) shouldBe true
      }
    }
  }

  @Test
  fun `a splice of two seconds keeps its timestamps`() {
    val original = read(fixture("three_audio_ts.ts"))
    val result = read(shiftSecondHalf(fixture("three_audio_ts.ts"), 2 * ticksPerSecond))
    result.tracks.indices.forEach { track ->
      val before = original.packets.filter { it.track == track }
      val after = result.packets.filter { it.track == track }
      val differences = before.indices.map { before[it].pts - after[it].pts }
      differences.distinct().sorted() shouldContainExactly listOf(0L, 2 * ticksPerSecond)
      val first = differences.indexOfFirst { it != 0L }
      differences.drop(first).all { it == 2 * ticksPerSecond } shouldBe true
    }
  }
}

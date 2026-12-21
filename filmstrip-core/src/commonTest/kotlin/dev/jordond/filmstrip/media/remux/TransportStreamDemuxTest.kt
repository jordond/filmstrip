package dev.jordond.filmstrip.media.remux

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.buffered
import kotlin.random.Random
import kotlin.test.Test

private const val SEED = 20261207
private const val DAMAGED_RUNS = 400

class TransportStreamDemuxTest {
  private val video = 0x1B to 0x101
  private val audio = 0x0F to 0x102

  private suspend fun read(
    bytes: ByteArray,
    withPayloads: Boolean = false,
    onPacket: suspend (Int) -> Unit = {},
  ): CollectedRemux {
    val tracks = probeTransportStream(sourceOf(bytes))
    return CollectedRemux(withPayloads, true, onPacket).also {
      demuxTransportStream(sourceOf(bytes), tracks, it, withPayloads)
    }
  }

  private fun videoPes(
    pts: Long,
    dts: Long,
    randomAccess: Boolean,
    vararg units: String,
  ): ByteArray = tsPackets(0x101, pes(0xE0, pts, annexB(*units), dts), randomAccess)

  private val intro = arrayOf(AUD, SPS_64X48, PPS, IDR)

  private suspend fun reason(bytes: ByteArray): String =
    runCatching { read(bytes) }.exceptionOrNull().let { (it as? MalformedRemux)?.reason ?: "no failure: $it" }

  @Test
  fun `a video access unit becomes length prefixed with its parameter sets kept`() =
    runTest {
      val bytes =
        transportStream(
          listOf(video),
          videoPes(90000, 87000, false, *intro),
          videoPes(93000, 90000, true, AUD, SLICE),
          videoPes(96000, 93000, false, AUD, SLICE),
        )
      val result = read(bytes, withPayloads = true)
      val track = result.tracks.single()
      track.number shouldBe 0x101L
      track.timescale shouldBe 90000L
      track.parameterSets.size shouldBe 2
      track.video!!.let { it.pixelWidth to it.pixelHeight } shouldBe (64 to 48)
      result.packets.map { it.isKey } shouldContainExactly listOf(true, true, false)
      result.packets.map { it.pts } shouldContainExactly listOf(90000L, 93000L, 96000L)
      result.packets.map { it.dts } shouldContainExactly listOf(87000L, 90000L, 93000L)
      result.packets[0].size shouldBe 29L
      result.payloads[0]!!.take(5) shouldContainExactly listOf<Byte>(0, 0, 0, 7, 0x67)
      result.payloads[1]!!.size shouldBe 9
    }

  @Test
  fun `reads packets of 192 bytes like those of 188`() =
    runTest {
      val bytes =
        transportStream(
          listOf(video),
          tsPackets(0x101, pes(0xE0, 90000, annexB(*intro), 87000), size = 192),
          size = 192,
        )
      read(bytes).packets.single().size shouldBe 29L
    }

  @Test
  fun `several ADTS frames in one PES are spaced by 1024 samples`() =
    runTest {
      val payload = adtsFrame(10) + adtsFrame(10) + adtsFrame(10)
      val bytes = transportStream(listOf(audio), tsPackets(0x102, pes(0xC0, 180000, payload)))
      val result = read(bytes, withPayloads = true)
      result.tracks
        .single()
        .codecPrivate
        .toList() shouldBe listOf<Byte>(0x11, 0x90.toByte())
      result.tracks
        .single()
        .audio!!
        .let { it.sampleRate to it.channels } shouldBe (48000.0 to 2)
      result.packets.map { it.pts } shouldContainExactly listOf(180000L, 181920L, 183840L)
      result.packets.map { it.size } shouldContainExactly listOf(10L, 10L, 10L)
      result.packets.map { it.duration } shouldContainExactly listOf<Long?>(1920L, 1920L, 1920L)
      result.payloads[0]!!.toList() shouldBe ByteArray(10) { it.toByte() }.toList()
    }

  @Test
  fun `a 33 bit timestamp wrap is unwrapped`() =
    runTest {
      val wrap = 1L shl 33
      val bytes =
        transportStream(
          listOf(video),
          videoPes(wrap - 3000, wrap - 3000, false, *intro),
          videoPes(0, 0, false, AUD, SLICE),
          videoPes(3000, 3000, false, AUD, SLICE),
        )
      read(bytes).packets.map { it.pts } shouldContainExactly listOf(wrap - 3000, wrap, wrap + 3000)
    }

  @Test
  fun `a jump past ten seconds is followed and a smaller step is kept`() =
    runTest {
      val jump = 20 * 90_000L
      val back = 2 * 90_000L
      val bytes =
        transportStream(
          listOf(video),
          videoPes(0, 0, false, *intro),
          videoPes(3000, 3000, false, AUD, SLICE),
          videoPes(6000, 6000, false, AUD, SLICE),
          videoPes(6000 + jump, 6000 + jump, false, AUD, SLICE),
          videoPes(9000 + jump, 9000 + jump, false, AUD, SLICE),
          videoPes(9000 + jump - back, 9000 + jump - back, false, AUD, SLICE),
        )
      read(bytes).packets.map { it.pts } shouldContainExactly listOf(0L, 3000L, 6000L, 9000L, 12000L, 12000L - back)
    }

  @Test
  fun `an oversized section is refused`() =
    runTest {
      val big = section(2, ByteArray(1100))
      val bytes = tsPackets(0, pat(0x100)) + tsPackets(0x100, big)
      reason(bytes + bytes) shouldContain "section"
    }

  @Test
  fun `an access unit with more parameter sets than the limit is refused`() =
    runTest {
      val bytes = transportStream(listOf(video), videoPes(90000, 87000, false, *intro, *Array(1100) { PPS }))

      reason(bytes) shouldContain "parameter sets"
    }

  private fun ue(value: Int): String {
    val code = (value + 1).toString(2)
    return "0".repeat(code.length - 1) + code
  }

  private fun avcSpsHex(
    widthMbs: Int,
    heightMbs: Int,
  ): String {
    val bits =
      "01000010" + "11000000" + "00011110" + ue(0) + ue(0) + ue(2) + ue(1) + "0" +
        ue(widthMbs - 1) + ue(heightMbs - 1) + "1" + "1" + "0" + "0" + "1"
    val body = bits.padEnd((bits.length + 7) / 8 * 8, '0').chunked(8).map { it.toInt(2) }
    val escaped = ArrayList<Int>()
    body.forEach {
      if (escaped.size >= 2 && escaped[escaped.size - 1] == 0 && escaped[escaped.size - 2] == 0 && it <= 3) escaped += 3
      escaped += it
    }
    return "67 " + escaped.joinToString(" ") { it.toString(16).padStart(2, '0') }
  }

  @Test
  fun `a picture wider than the limit is refused by name`() =
    runTest {
      val wide = transportStream(listOf(video), videoPes(90000, 87000, false, AUD, avcSpsHex(4097, 3), PPS, IDR))
      val tall = transportStream(listOf(video), videoPes(90000, 87000, false, AUD, avcSpsHex(4, 4097), PPS, IDR))

      reason(wide) shouldContain "65552 x 48 picture"
      reason(tall) shouldContain "64 x 65552 picture"
      read(transportStream(listOf(video), videoPes(90000, 87000, false, AUD, avcSpsHex(4095, 3), PPS, IDR)))
        .tracks
        .single()
        .video!!
        .pixelWidth shouldBe 65520
    }

  @Test
  fun `a PMT shorter than its header is refused as malformed`() =
    runTest {
      for (body in 0..8) {
        val short = section(2, ByteArray(body))
        val bytes = tsPackets(0, pat(0x100)) + tsPackets(0x100, short)
        reason(bytes + bytes) shouldContain "PMT"
      }
    }

  @Test
  fun `a PES whose length ends inside its own header is refused as malformed`() =
    runTest {
      val short =
        pes(0xC0, 180000, adtsFrame(10)).also {
          it[4] = 0
          it[5] = 1
        }
      val bytes = transportStream(listOf(audio), tsPackets(0x102, short))

      val failure = runCatching { read(bytes, withPayloads = true) }.exceptionOrNull()
      (failure as MalformedRemux).reason shouldContain "shorter than its header"
    }

  @Test
  fun `damaged streams fail only as malformed`() =
    runTest {
      val clean =
        transportStream(
          listOf(video, audio),
          videoPes(0, 0, true, *intro),
          videoPes(3000, 3000, false, SLICE),
          tsPackets(0x102, pes(0xC0, 0, adtsFrame(40) + adtsFrame(40))),
        )
      val random = Random(SEED)
      repeat(DAMAGED_RUNS) {
        val bytes = clean.copyOf()
        repeat(1 + random.nextInt(4)) { bytes[random.nextInt(bytes.size)] = random.nextInt().toByte() }
        val failure = runCatching { read(bytes) }.exceptionOrNull()
        withClue("seed $it") { (failure == null || failure is MalformedRemux) shouldBe true }
      }
    }

  @Test
  fun `a PES holding more audio frames than the limit is refused`() =
    runTest {
      val frames = (0..MAX_FRAMES_PER_PES).map { adtsFrame(0) }.reduce { a, b -> a + b }
      val bytes = transportStream(listOf(audio), tsPackets(0x102, pes(0xC0, 0, frames)))
      reason(bytes) shouldContain "audio frames"
    }

  @Test
  fun `an audio PES past its limit is refused`() =
    runTest {
      val bytes = transportStream(listOf(audio), tsPackets(0x102, pes(0xC0, 0, ByteArray(MAX_AUDIO_PES_BYTES.toInt()))))
      reason(bytes) shouldContain "PES past $MAX_AUDIO_PES_BYTES"
    }

  @Test
  fun `more than sixty four elementary streams are refused`() =
    runTest {
      val streams = (0 until 65).map { 0x0F to (0x200 + it) }
      reason(transportStream(streams, tsPackets(0x200, pes(0xC0, 0, adtsFrame(4))))) shouldContain "elementary"
    }

  @Test
  fun `a stream that loses sync is refused`() =
    runTest {
      val bytes = transportStream(listOf(video), videoPes(0, 0, false, *intro))
      bytes[188 * 2] = 0
      reason(bytes) shouldContain "sync"
      reason(ByteArray(400) { 7 }) shouldContain "not a transport stream"
    }

  @Test
  fun `a PES past the limit is refused`() =
    runTest {
      val head = transportStream(listOf(video), tsPackets(0x101, pes(0xE0, 0, annexB(*intro))).copyOf(188))
      val filler = tsPackets(0x101, ByteArray(184)).copyOf(188).also { it[1] = (it[1].toInt() and 0xBF).toByte() }
      val source = Repeating(head, filler, MAX_PES_BYTES / 184 + 10).buffered()
      val failure = runCatching { probeTransportStream(source) }.exceptionOrNull()
      (failure as MalformedRemux).reason shouldContain "PES"
    }

  @Test
  fun `many open PES each under the cap are refused by the total`() =
    runTest {
      val pids = listOf(0x101, 0x102, 0x103)
      val starts = pids.map { tsPackets(it, pes(0xE0, 0, annexB(*intro))).copyOf(188) }.reduce { a, b -> a + b }
      val head = transportStream(pids.map { 0x1B to it }, starts)
      val filler =
        pids
          .map { pid -> tsPackets(pid, ByteArray(184)).copyOf(188).also { it[1] = (it[1].toInt() and 0xBF).toByte() } }
          .reduce { a, b -> a + b }
      val times = (MAX_PES_BYTES * 2 / 3) / 184
      val failure = runCatching { probeTransportStream(Repeating(head, filler, times).buffered()) }.exceptionOrNull()
      (failure as MalformedRemux).reason shouldContain "open at once"
    }

  @Test
  fun `a long stream stops when cancelled`() =
    runTest {
      val filler = ByteArray(50_000) { 5 }
      val units =
        Array(100) {
          val unit = if (it == 0) annexB(*intro) + filler else annexB(AUD, SLICE) + filler
          tsPackets(0x101, pes(0xE0, it * 3000L, unit, it * 3000L))
        }
      val bytes = transportStream(listOf(video), *units)
      var seen = 0
      val job =
        launch(start = CoroutineStart.UNDISPATCHED) {
          read(bytes) {
            seen = it
            if (it == 5) currentCoroutineContext()[Job]!!.cancel()
          }
        }
      job.join()
      job.isCancelled shouldBe true
      (seen < 100) shouldBe true
    }
}

private class Repeating(
  private val head: ByteArray,
  private val unit: ByteArray,
  private var times: Long,
) : RawSource {
  private var sent = 0

  override fun readAtMostTo(
    sink: Buffer,
    byteCount: Long,
  ): Long {
    if (sent < head.size) {
      val take = minOf(head.size - sent, byteCount.toInt())
      sink.write(head, sent, sent + take)
      sent += take
      return take.toLong()
    }
    if (times == 0L) return -1
    times--
    sink.write(unit)
    return unit.size.toLong()
  }

  override fun close() {}
}

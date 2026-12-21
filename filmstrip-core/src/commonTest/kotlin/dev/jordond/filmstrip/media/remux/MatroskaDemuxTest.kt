package dev.jordond.filmstrip.media.remux

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.days

class MatroskaDemuxTest {
  private val frame = byteArrayOf(1, 2, 3, 4)

  private fun file(
    vararg clusters: ByteArray,
    scale: Long? = null,
    entries: List<ByteArray> = listOf(videoEntry(), audioEntry()),
    unknownSegment: Boolean = false,
  ): ByteArray =
    mkvFile(
      segmentChildren = listOf(infoElement(scale), tracksElement(*entries.toTypedArray())) + clusters.toList(),
      unknownSegment = unknownSegment,
    )

  private suspend fun reason(bytes: ByteArray): String =
    runCatching { demuxed(bytes) }.exceptionOrNull().let { (it as? MalformedRemux)?.reason ?: "no failure: $it" }

  @Test
  fun `reads tracks and simple blocks with their payloads`() =
    runTest {
      val bytes =
        file(
          clusterElement(
            100,
            simpleBlock(1, 0, frame),
            simpleBlock(2, 5, frame + frame, key = false),
          ),
        )
      val result = demuxed(bytes, withPayloads = true)
      result.tracks.map { it.number to it.kind } shouldContainExactly
        listOf(1L to RemuxKind.Video, 2L to RemuxKind.Audio)
      result.packets.map { Triple(it.track, it.pts, it.isKey) } shouldContainExactly
        listOf(Triple(0, 100L, true), Triple(1, 105L, false))
      result.packets.map { it.size } shouldContainExactly listOf(4L, 8L)
      result.payloads[1]!!.toList() shouldBe (frame + frame).toList()
      result.tracks[0].timescale shouldBe 1000L
    }

  @Test
  fun `skips payloads in the table pass`() =
    runTest {
      val result = demuxed(file(clusterElement(0, simpleBlock(1, 0, frame))))
      result.payloads.single() shouldBe null
      result.packets.single().size shouldBe 4L
    }

  @Test
  fun `reads every lacing`() =
    runTest {
      val xiph = blockBody(2, 0, 0x82, byteArrayOf(2), byteArrayOf(1, 2), ByteArray(6))
      val ebml = blockBody(2, 10, 0x86, byteArrayOf(2), vint(3), byteArrayOf(0xBE.toByte()), ByteArray(10))
      val fixed = blockBody(2, 20, 0x84, byteArrayOf(2), ByteArray(9))
      val result = demuxed(file(clusterElement(0, element(0xA3L, xiph), element(0xA3L, ebml), element(0xA3L, fixed))))
      result.packets.map { it.size } shouldContainExactly listOf(1L, 2L, 3L, 3L, 2L, 5L, 3L, 3L, 3L)
    }

  @Test
  fun `spaces laced frames by the default duration`() =
    runTest {
      val entry = audioEntry(extra = listOf(uintElement(0x23E383L, 20_000_000)))
      val laced = element(0xA3L, blockBody(2, 0, 0x84, byteArrayOf(2), ByteArray(9)))
      val result = demuxed(file(clusterElement(1000, laced), entries = listOf(videoEntry(), entry)))
      result.packets.map { it.pts } shouldContainExactly listOf(1000L, 1020L, 1040L)
    }

  @Test
  fun `reads an unknown size segment and cluster`() =
    runTest {
      val bytes =
        file(
          unknownCluster(0, simpleBlock(1, 0, frame)),
          unknownCluster(40, simpleBlock(1, 0, frame)),
          unknownSegment = true,
        )
      demuxed(bytes).packets.map { it.pts } shouldContainExactly listOf(0L, 40L)
    }

  @Test
  fun `reads block group duration padding and reference`() =
    runTest {
      val key =
        element(
          0xA0L,
          element(0xA1L, blockBody(2, 0, 0, frame)),
          uintElement(0x9BL, 21),
          element(0x75A2L, byteArrayOf(0x01, 0x00)),
        )
      val delta = element(0xA0L, element(0xA1L, blockBody(1, 40, 0, frame)), element(0xFBL, byteArrayOf(0x7F)))
      val result = demuxed(file(clusterElement(0, key, delta)))
      result.packets.map { it.isKey } shouldContainExactly listOf(true, false)
      result.packets[0].duration shouldBe 21L
      result.packets[0].discardPaddingNanos shouldBe 256L
      result.packets[1].duration shouldBe null
      val payloads = demuxed(file(clusterElement(0, key)), withPayloads = true)
      payloads.payloads.single()!!.toList() shouldBe frame.toList()
    }

  @Test
  fun `keeps a negative block timestamp`() =
    runTest {
      val result = demuxed(file(clusterElement(0, simpleBlock(2, -21, frame))))
      result.packets.single().pts shouldBe -21L
    }

  @Test
  fun `a codec delay moves presentation earlier`() =
    runTest {
      val delay = element(0x56AAL, byteArrayOf(0x01, 0x45, 0x85.toByte(), 0x55))
      val entries = listOf(videoEntry(), audioEntry(extra = listOf(delay)))
      demuxed(file(clusterElement(0, simpleBlock(2, 0, frame)), entries = entries)).packets.single().pts shouldBe -21L
    }

  @Test
  fun `an opus pre-skip is the OpusHead's whatever the codec delay says`() =
    runTest {
      val head =
        "OpusHead".encodeToByteArray() + byteArrayOf(1, 2, 0x38, 0x01, 0x80.toByte(), 0xBB.toByte(), 0, 0, 0, 0, 0)
      val private = element(0x63A2L, head)

      suspend fun delayOf(extra: List<ByteArray>): Long =
        demuxed(file(clusterElement(0, simpleBlock(2, 0, frame)), entries = listOf(audioEntry(2, "A_OPUS", extra))))
          .tracks
          .single()
          .codecDelayNanos

      delayOf(listOf(private, element(0x56AAL, byteArrayOf(0x04, 0xC4.toByte(), 0xB4.toByte(), 0x00)))) shouldBe
        6_500_000L
      delayOf(listOf(private)) shouldBe 6_500_000L
      delayOf(listOf(element(0x56AAL, byteArrayOf(0x04, 0xC4.toByte(), 0xB4.toByte(), 0x00)))) shouldBe 80_000_000L
    }

  @Test
  fun `a timescale that is not a divisor of a second keeps exact ticks`() =
    runTest {
      val result = demuxed(file(clusterElement(7, simpleBlock(1, 0, frame)), scale = 3))
      result.tracks[0].timescale shouldBe 1_000_000_000L
      result.packets.single().pts shouldBe 21L
      val millis = demuxed(file(clusterElement(7, simpleBlock(1, 0, frame)), scale = 1_000_000))
      millis.tracks[0].timescale shouldBe 1000L
      val micros = demuxed(file(clusterElement(7, simpleBlock(1, 0, frame)), scale = 1000))
      micros.tracks[0].timescale shouldBe 1_000_000L
    }

  @Test
  fun `a zero timescale is refused`() =
    runTest { reason(file(clusterElement(0), scale = 0)) shouldContain "TimestampScale" }

  @Test
  fun `a timestamp past the movie limit is refused`() =
    runTest {
      val days = 7.days.inWholeMilliseconds
      demuxed(file(clusterElement(days, simpleBlock(1, 0, frame)))).packets.size shouldBe 1
      reason(file(clusterElement(days + 1, simpleBlock(1, 0, frame)))) shouldContain "timestamp"
    }

  @Test
  fun `strips a header and puts it back in front`() =
    runTest {
      val strip =
        element(
          0x6D80L,
          element(0x6240L, element(0x5034L, uintElement(0x4254L, 3), element(0x4255L, byteArrayOf(9, 8)))),
        )
      val result =
        demuxed(
          file(clusterElement(0, simpleBlock(1, 0, frame)), entries = listOf(videoEntry(extra = listOf(strip)))),
          true,
        )
      result.packets
        .single()
        .prefix
        .toList() shouldBe listOf<Byte>(9, 8)
      result.packets.single().size shouldBe 6L
    }

  @Test
  fun `zlib and encryption are refused by name`() =
    runTest {
      val zlib = element(0x6D80L, element(0x6240L, element(0x5034L, uintElement(0x4254L, 0))))
      val defaulted = element(0x6D80L, element(0x6240L, element(0x5034L)))
      val encrypted = element(0x6D80L, element(0x6240L, uintElement(0x5033L, 1), element(0x5035L)))
      reason(file(entries = listOf(videoEntry(extra = listOf(zlib))))) shouldContain "zlib"
      reason(file(entries = listOf(videoEntry(extra = listOf(defaulted))))) shouldContain "zlib"
      reason(file(entries = listOf(videoEntry(extra = listOf(encrypted))))) shouldContain "encrypted"
    }

  @Test
  fun `reads language default flag colour and roll`() =
    runTest {
      val colour =
        element(
          0x55B0L,
          uintElement(0x55B1L, 1),
          uintElement(0x55BAL, 16),
          uintElement(0x55BBL, 9),
          uintElement(0x55B9L, 2),
        )
      val projection = element(0x7670L, element(0x7675L, byteArrayOf(0x42, -76, 0, 0)))
      val video =
        videoEntry(
          video =
            listOf(
              uintElement(0xB0L, 320),
              uintElement(0xBAL, 240),
              uintElement(0x54B0L, 640),
              uintElement(0x54BAL, 240),
              colour,
              projection,
            ),
        )
      val audio =
        audioEntry(
          extra =
            listOf(
              uintElement(0x88L, 0),
              stringElement(0x22B59CL, "fre"),
              stringElement(0x22B59DL, "fra"),
              element(0x56AAL, byteArrayOf(0x04, 0x4B)),
            ),
        )
      val result = demuxed(file(entries = listOf(video, audio)))
      val (v, a) = result.tracks
      v.video!!.displayWidth shouldBe 640
      v.video!!.colour!!.let { listOf(it.matrix, it.transfer, it.primaries, it.isFullRange) } shouldContainExactly
        listOf(1, 16, 9, true)
      v.video!!.rollDegrees shouldBe 90.0
      v.isDefault shouldBe true
      a.isDefault shouldBe false
      a.language shouldBe "fra"
      a.codecDelayNanos shouldBe 1099L
    }

  @Test
  fun `a language that is not three letters is dropped`() =
    runTest {
      val audio = audioEntry(extra = listOf(stringElement(0x22B59DL, "en-US"), stringElement(0x22B59CL, "und")))
      demuxed(file(entries = listOf(videoEntry(), audio))).tracks[1].language shouldBe null
    }

  @Test
  fun `refuses a file that is not Matroska`() =
    runTest {
      reason(byteArrayOf(0, 0, 0, 0x18, 0x66, 0x74, 0x79, 0x70)) shouldContain "EBML"
      reason(mkvFile(docType = "ogg", segmentChildren = emptyList())) shouldContain "DocType"
    }

  @Test
  fun `an id of five bytes is refused`() = runTest { reason(byteArrayOf(0x08, 1, 2, 3, 4)) shouldContain "id longer" }

  @Test
  fun `a size of nine bytes is refused`() =
    runTest {
      val header = idBytes(0x1A45DFA3L) + byteArrayOf(0x00, 1, 2, 3, 4, 5, 6, 7, 8)
      reason(header) shouldContain "size longer"
    }

  @Test
  fun `nesting past sixteen levels is refused`() {
    val reader = EbmlReader(sourceOf(ByteArray(0)))

    fun descend(depth: Int) {
      reader.enter()
      if (depth < 16) descend(depth + 1)
    }
    reader.enter()
    descend(2)
    val failure = assertFailsWith<MalformedRemux> { reader.enter() }
    failure.reason shouldContain "nested"
  }

  @Test
  fun `a codec private past a mebibyte is refused`() =
    runTest {
      val big = element(0x63A2L, ByteArray((1 shl 20) + 1))
      reason(file(entries = listOf(videoEntry(extra = listOf(big))))) shouldContain "element of"
      val limit = element(0x63A2L, ByteArray(1 shl 20))
      demuxed(file(entries = listOf(videoEntry(extra = listOf(limit))))).tracks[0].codecPrivate.size shouldBe (1 shl 20)
    }

  @Test
  fun `sixty five tracks are refused`() =
    runTest {
      val many = (1L..65L).map { audioEntry(number = it) }
      reason(file(entries = many)) shouldContain "tracks"
      demuxed(file(entries = many.take(64))).tracks.size shouldBe 64
    }

  @Test
  fun `a frame claiming more than the limit is refused before it is read`() =
    runTest {
      val claimed = idBytes(0xA3L) + vint((256L shl 20) + 8) + blockBody(1, 0, 0x80)
      val bytes =
        file(idBytes(0x1F43B675L) + vint(300L shl 20) + uintElement(0xE7L, 0) + claimed, unknownSegment = true)
      reason(bytes) shouldContain "frame past"
    }

  @Test
  fun `a frame claiming more bytes than the file has fails on the bytes left`() =
    runTest {
      val claimed = idBytes(0xA3L) + vint(100L shl 20) + blockBody(1, 0, 0x80) + frame
      val bytes =
        file(idBytes(0x1F43B675L) + vint(200L shl 20) + uintElement(0xE7L, 0) + claimed, unknownSegment = true)
      reason(bytes) shouldContain "truncated"
    }

  @Test
  fun `a lace of 256 frames is refused and 255 is read`() =
    runTest {
      val over = element(0xA3L, blockBody(1, 0, 0x84, byteArrayOf(-1), ByteArray(256)))
      reason(file(clusterElement(0, over))) shouldContain "lace of 256"
      val within = element(0xA3L, blockBody(1, 0, 0x84, byteArrayOf(-2), ByteArray(255)))
      demuxed(file(clusterElement(0, within))).packets.size shouldBe 255
    }

  @Test
  fun `a lace past its block is refused`() =
    runTest {
      val xiph = element(0xA3L, blockBody(1, 0, 0x82, byteArrayOf(1), byteArrayOf(50), ByteArray(10)))
      reason(file(clusterElement(0, xiph))) shouldContain "lace"
      val fixed = element(0xA3L, blockBody(1, 0, 0x84, byteArrayOf(1), ByteArray(5)))
      reason(file(clusterElement(0, fixed))) shouldContain "divide"
    }

  @Test
  fun `more than sixteen mebi samples are refused`() =
    runTest {
      val block = element(0xA3L, blockBody(1, 0, 0x84, byteArrayOf(-2), ByteArray(255)))
      val cluster = clusterElement(0, *Array(65_800) { block })
      val failure = runCatching { demuxed(file(cluster), keep = false) }.exceptionOrNull()
      (failure as MalformedRemux).reason shouldContain "samples"
    }

  @Test
  fun `a truncated file is refused`() =
    runTest {
      val bytes = file(clusterElement(0, simpleBlock(1, 0, frame)))
      reason(bytes.copyOf(bytes.size - 2)) shouldContain "truncated"
    }

  @Test
  fun `a cluster before the tracks is refused`() =
    runTest { reason(mkvFile(segmentChildren = listOf(clusterElement(0)))) shouldContain "before Tracks" }

  @Test
  fun `a long cluster stops when cancelled`() =
    runTest {
      val blocks = Array(2000) { simpleBlock(1, 0, frame) }
      val bytes = file(clusterElement(0, *blocks))
      var seen = 0
      val job =
        launch(start = CoroutineStart.UNDISPATCHED) {
          demuxed(bytes) {
            seen = it
            if (it == 300) currentCoroutineContext()[Job]!!.cancel()
          }
        }
      job.join()
      job.isCancelled shouldBe true
      (seen < 700) shouldBe true
    }
}

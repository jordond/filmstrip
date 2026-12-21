package dev.jordond.filmstrip.media.remux

import dev.jordond.filmstrip.media.movieAudioTrackIdsOf
import dev.jordond.filmstrip.media.trackHeadersOf
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlin.test.Test

class Mp4RemuxTest {
  private val frame = byteArrayOf(1, 2, 3, 4)
  private val avcC = element(0x63A2L, byteArrayOf(1, 0x42, 0, 0x1E, 0xFF.toByte(), 0xE0.toByte(), 0))
  private val asc = element(0x63A2L, byteArrayOf(0x12, 0x10))

  private fun video(number: Long = 1) = videoEntry(number, extra = listOf(avcC))

  private fun audio(
    number: Long,
    default: Boolean = true,
    language: String? = null,
  ) = audioEntry(
    number,
    extra =
      listOf(asc, uintElement(0x88L, if (default) 1 else 0)) +
        listOfNotNull(language?.let { stringElement(0x22B59CL, it) }),
  )

  private fun mkv(
    entries: List<ByteArray>,
    vararg blocks: ByteArray,
  ): ByteArray =
    mkvFile(
      segmentChildren = listOf(infoElement(), tracksElement(*entries.toTypedArray()), clusterElement(1000, *blocks)),
    )

  private suspend fun remuxed(bytes: ByteArray): ByteArray {
    val out = Buffer()
    remuxToMp4({ sourceOf(bytes) }, out)
    return out.readByteArray()
  }

  private fun mp4(bytes: ByteArray) = Mp4(bytes)

  private suspend fun headers(bytes: ByteArray) =
    checkNotNull(
      trackHeadersOf(bytes.size.toLong()) { start, count ->
        bytes.copyOfRange(
          start.toInt(),
          minOf(
            bytes.size,
            start.toInt() + count,
          ),
        )
      },
    )

  @Test
  fun `audio tracks take ids from one and video follows`() =
    runTest {
      val bytes =
        remuxed(
          mkv(
            listOf(video(1), audio(2), audio(3)),
            simpleBlock(1, 0, frame),
            simpleBlock(2, 0, frame),
            simpleBlock(3, 0, frame),
          ),
        )
      headers(bytes).map { it.id to it.isSound } shouldContainExactly listOf(1L to true, 2L to true, 3L to false)
      movieAudioTrackIdsOf(
        bytes.size.toLong(),
        { s, c -> bytes.copyOfRange(s.toInt(), minOf(bytes.size, s.toInt() + c)) },
        2,
      ).size shouldBe 2
    }

  @Test
  fun `enabled bits and languages follow the source`() =
    runTest {
      val bytes =
        remuxed(
          mkv(
            listOf(video(1), audio(2, default = false, language = "fra"), audio(3, language = "eng")),
            simpleBlock(1, 0, frame),
            simpleBlock(2, 0, frame),
            simpleBlock(3, 0, frame),
          ),
        )
      headers(bytes).map { Triple(it.isEnabled, it.language, it.isVideo) } shouldContainExactly
        listOf(Triple(false, "fra", false), Triple(true, "eng", false), Triple(true, "und", true))
    }

  @Test
  fun `an audio track that starts later gets an empty edit and the movie starts at the video`() =
    runTest {
      val bytes =
        remuxed(
          mkv(
            listOf(video(1), audio(2)),
            simpleBlock(1, 20, frame),
            simpleBlock(1, 60, frame, key = false),
            simpleBlock(2, 70, frame),
            simpleBlock(2, 90, frame),
          ),
        )
      val file = mp4(bytes)
      val (audioTrack, videoTrack) = file.traks
      file.edits(audioTrack).first() shouldBe (50L to -1L)
      file.edits(videoTrack).size shouldBe 1
      file.edits(videoTrack).single().second shouldBe 0L
      file.movieDuration() shouldBe 90L
    }

  @Test
  fun `an origin below zero is absorbed`() =
    runTest {
      val bytes =
        remuxed(
          mkv(
            listOf(video(1), audio(2)),
            simpleBlock(2, -10, frame),
            simpleBlock(1, 0, frame),
            simpleBlock(2, 10, frame),
          ),
        )
      val file = mp4(bytes)
      val (audioTrack, videoTrack) = file.traks
      file.edits(audioTrack).size shouldBe 1
      file.edits(videoTrack).first() shouldBe (10L to -1L)
    }

  private suspend fun refusal(bytes: ByteArray): String =
    runCatching { remuxed(bytes) }.exceptionOrNull().let { (it as? MalformedRemux)?.reason ?: "no failure: $it" }

  private fun hostile(vararg children: ByteArray) =
    mkvFile(segmentChildren = listOf(infoElement(), tracksElement(video()), *children))

  @Test
  fun `a picture wider than 65535 is refused`() =
    runTest {
      val wide =
        videoEntry(1, extra = listOf(avcC), video = listOf(uintElement(0xB0L, 70_000), uintElement(0xBAL, 240)))
      val bytes =
        mkvFile(
          segmentChildren = listOf(infoElement(), tracksElement(wide), clusterElement(0, simpleBlock(1, 0, frame))),
        )
      refusal(bytes) shouldContain "picture"
    }

  @Test
  fun `a cluster timestamp that would wrap is refused`() =
    runTest {
      refusal(hostile(clusterElement(Long.MAX_VALUE, simpleBlock(1, 0, frame)))) shouldContain "Cluster timestamp"
      refusal(hostile(clusterElement(1L shl 50, simpleBlock(1, 0, frame)))) shouldContain "Cluster timestamp"
    }

  @Test
  fun `a block duration past the movie limit is refused`() =
    runTest {
      val group =
        element(
          0xA0L,
          element(0xA1L, blockBody(1, 0, 0x80, frame)),
          uintElement(0x9BL, Long.MAX_VALUE),
        )
      refusal(hostile(clusterElement(0, group))) shouldContain "BlockDuration"
    }

  @Test
  fun `a discard padding past the movie limit is refused`() =
    runTest {
      val group =
        element(
          0xA0L,
          element(0xA1L, blockBody(1, 0, 0x80, frame)),
          element(0x75A2L, ByteArray(8) { if (it == 0) 0x7F else 0xFF.toByte() }),
        )
      refusal(hostile(clusterElement(0, group))) shouldContain "DiscardPadding"
    }

  @Test
  fun `a gap that does not fit 32 bits of ticks is refused`() =
    runTest {
      val bytes =
        mkvFile(
          segmentChildren =
            listOf(
              infoElement(1),
              tracksElement(video()),
              clusterElement(0, simpleBlock(1, 0, frame)),
              clusterElement(5_000_000_000L, simpleBlock(1, 0, frame)),
            ),
        )
      refusal(bytes) shouldContain "32 bits"
    }

  private fun track(kind: RemuxKind) =
    RemuxTrack(
      1,
      kind,
      "V_MPEG4/ISO/AVC",
      byteArrayOf(1, 0x42, 0, 0x1E),
      0,
      true,
      null,
      1000,
      null,
      RemuxVideo(16, 16, 16, 16, null, null),
      null,
      ByteArray(0),
    )

  private fun tablesOf(sizes: List<Long>): SampleTables {
    val tables = SampleTables(listOf(track(RemuxKind.Video)))
    sizes.forEachIndexed { i, size -> tables.add(RemuxPacket(0, i * 40L, 40, true, ByteArray(0), size, 0)) }
    return tables
  }

  @Test
  fun `a table past its byte budget is refused`() {
    val tables = SampleTables(listOf(track(RemuxKind.Video)))
    val packet = RemuxPacket(0, 0, 40, true, ByteArray(0), 1, 0)
    repeat(MAX_SAMPLES.toInt()) { tables.add(packet) }
    val failure = runCatching { tables.add(packet) }.exceptionOrNull()

    (failure as MalformedRemux).reason shouldContain "bytes of sample tables"
  }

  @Test
  fun `a file under 4 GiB keeps narrow offsets and a small mdat`() {
    val layout = layoutOf(tablesOf(listOf(1000, 1000)))
    layout.isWide shouldBe false
    layout.isLarge shouldBe false
  }

  @Test
  fun `offsets past 4 GiB switch to co64`() {
    val layout = layoutOf(tablesOf(listOf(2_147_483_600, 2_147_483_600)))
    layout.isWide shouldBe true
    layout.isLarge shouldBe false
  }

  @Test
  fun `a payload past 4 GiB writes the large mdat header`() {
    val layout = layoutOf(tablesOf(listOf(200_000_000, 200_000_000, 200_000_000).let { List(24) { 200_000_000L } }))
    layout.isLarge shouldBe true
    layout.isWide shouldBe true
    Mp4(layout.head).int(layout.head.size - 16) shouldBe 1
  }

  private fun rolled(degrees: Float) =
    videoEntry(
      1,
      extra = listOf(avcC),
      video =
        listOf(
          uintElement(0xB0L, 320),
          uintElement(0xBAL, 240),
          element(
            0x7670L,
            element(
              0x7675L,
              degrees.toBits().let { b ->
                ByteArray(4) { (b shr (8 * (3 - it))).toByte() }
              },
            ),
          ),
        ),
    )

  private suspend fun matrixOf(degrees: Float): List<Int> {
    val bytes = remuxed(mkv(listOf(rolled(degrees)), simpleBlock(1, 0, frame)))
    val file = mp4(bytes)
    val tkhd = file.find(file.traks.single(), "tkhd")
    return listOf(0, 4, 12, 16).map { file.int(tkhd.start + 52 + it) shr 16 }
  }

  @Test
  fun `a roll of a quarter turn lands in the tkhd matrix`() =
    runTest {
      matrixOf(0f) shouldContainExactly listOf(1, 0, 0, 1)
      matrixOf(90f) shouldContainExactly listOf(0, -1, 1, 0)
      matrixOf(180f) shouldContainExactly listOf(-1, 0, 0, -1)
      matrixOf(270f) shouldContainExactly listOf(0, 1, -1, 0)
      matrixOf(-90f) shouldContainExactly listOf(0, 1, -1, 0)
    }

  @Test
  fun `another roll is refused by name`() =
    runTest {
      val failure = runCatching { matrixOf(45f) }.exceptionOrNull()
      (failure is RemuxRefusal) shouldBe true
      failure!!.message!!.contains("roll of 0, 90, 180 or 270 degrees") shouldBe true
    }

  @Test
  fun `the key frame head of a vp9 track reaches its vpcC`() =
    runTest {
      val key = byteArrayOf(0x82.toByte(), 0x49, 0x83.toByte(), 0x42, 0x40, 0, 0, 0)
      val bytes =
        remuxed(mkv(listOf(videoEntry(1, codec = "V_VP9")), simpleBlock(1, 0, key), simpleBlock(1, 40, frame)))
      val file = mp4(bytes)
      val stsd = file.find(file.traks.single(), "mdia", "minf", "stbl", "stsd")
      bytes.decodeToString(stsd.start + 12, stsd.start + 16) shouldBe "vp09"
      bytes.decodeToString(stsd.start, stsd.end).contains("vpcC") shouldBe true
    }

  private fun opusBlocks(
    lastDuration: Long,
    padding: ByteArray = byteArrayOf(0, 0xC6.toByte(), 0x5D, 0x40),
  ): List<ByteArray> =
    listOf(
      simpleBlock(2, 0, frame),
      simpleBlock(2, 20, frame),
      element(
        0xA0L,
        element(0xA1L, blockBody(2, 40, 0x80, frame)),
        uintElement(0x9BL, lastDuration),
        element(0x75A2L, padding),
      ),
    )

  @Test
  fun `the padding at the end of an opus track is taken off once`() =
    runTest {
      listOf(7L, 20L).forEach { duration ->
        val opus = audioEntry(2, codec = "A_OPUS", extra = listOf(uintElement(0x23E383L, 20_000_000)))
        val bytes = remuxed(mkv(listOf(opus), *opusBlocks(duration).toTypedArray()))
        val file = mp4(bytes)
        file.edits(file.traks.single()).last().first shouldBe 47L
      }
    }

  @Test
  fun `a padding between two ticks rounds to the nearest one`() =
    runTest {
      val opus = audioEntry(2, codec = "A_OPUS", extra = listOf(uintElement(0x23E383L, 20_000_000)))
      val padding = byteArrayOf(0, 0xCE.toByte(), 0xA1.toByte(), 0x22)
      val bytes = remuxed(mkv(listOf(opus), *opusBlocks(20, padding).toTypedArray()))
      val file = mp4(bytes)
      file.edits(file.traks.single()).last().first shouldBe 46L
    }

  @Test
  fun `an opus pre-skip that is half a tick rounds up so the video starts at zero`() =
    runTest {
      val key = byteArrayOf(0x82.toByte(), 0x49, 0x83.toByte(), 0x42, 0x40, 0, 0, 0)
      val opus = audioEntry(2, codec = "A_OPUS", extra = listOf(uintElement(0x56AAL, 6_500_000)))
      val bytes =
        remuxed(
          mkv(
            listOf(videoEntry(1, codec = "V_VP9"), opus),
            simpleBlock(2, 0, frame),
            simpleBlock(2, 20, frame),
            simpleBlock(1, 0, key),
            simpleBlock(1, 40, frame),
          ),
        )
      val file = mp4(bytes)
      file.traks.map { file.edits(it).size } shouldContainExactly listOf(1, 1)
    }
}

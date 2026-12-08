package dev.jordond.filmstrip.media.remux

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.test.Test

class SampleEntriesTest {
  private fun hex(text: String): ByteArray =
    text
      .filter { !it.isWhitespace() }
      .chunked(2)
      .map { it.toInt(16).toByte() }
      .toByteArray()

  private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

  private fun videoTrack(
    codec: String,
    private: ByteArray = ByteArray(0),
    sets: List<ByteArray> = emptyList(),
    video: RemuxVideo = RemuxVideo(640, 480, 640, 480, null, null),
  ) = RemuxTrack(1, RemuxKind.Video, codec, private, 0, true, null, 1000, null, video, null, ByteArray(0), sets)

  private fun audioTrack(
    codec: String,
    private: ByteArray = ByteArray(0),
    audio: RemuxAudio = RemuxAudio(48000.0, 2, null),
    delay: Long = 0,
  ) = RemuxTrack(2, RemuxKind.Audio, codec, private, delay, true, null, 1000, null, null, audio, ByteArray(0))

  private fun children(
    entry: ByteArray,
    skip: Int,
  ): List<Pair<String, ByteArray>> {
    val out = ArrayList<Pair<String, ByteArray>>()
    var at = skip
    while (at + 8 <= entry.size) {
      val size = (0..3).fold(0) { v, i -> (v shl 8) or (entry[at + i].toInt() and 0xFF) }
      out += entry.decodeToString(at + 4, at + 8) to entry.copyOfRange(at + 8, at + size)
      at += size
    }
    return out
  }

  private fun visualChildren(entry: ByteArray) = children(entry, 8 + 78)

  private fun audioChildren(entry: ByteArray) = children(entry, 8 + 28)

  private val fixtureHvcC =
    hex(
      "0101600000009000000000003cf000fcfdf8f800000f03200001001840010c01ffff01600000030090000003000003003c959809" +
        "210001002a42010101600000030090000003000003003ca00a080f165959a4932bc05a020000030002000003003c1022" +
        "000100074401c172b46240",
    )

  private fun setsOf(hvcC: ByteArray): List<ByteArray> {
    val sets = ArrayList<ByteArray>()
    var at = 23
    repeat(hvcC[22].toInt()) {
      val count = ((hvcC[at + 1].toInt() and 0xFF) shl 8) or (hvcC[at + 2].toInt() and 0xFF)
      at += 3
      repeat(count) {
        val length = ((hvcC[at].toInt() and 0xFF) shl 8) or (hvcC[at + 1].toInt() and 0xFF)
        sets += hvcC.copyOfRange(at + 2, at + 2 + length)
        at += 2 + length
      }
    }
    return sets
  }

  @Test
  fun `hvcC built from the parameter sets equals the muxer's`() {
    hevcConfigOf(setsOf(fixtureHvcC)).toHex() shouldBe fixtureHvcC.toHex()
  }

  @Test
  fun `hevc entry carries the CodecPrivate hvcC as it is`() {
    val entry = sampleEntryOf(videoTrack("V_MPEGH/ISO/HEVC", fixtureHvcC), null)
    entry.decodeToString(4, 8) shouldBe "hvc1"
    visualChildren(entry).first { it.first == "hvcC" }.second.toHex() shouldBe fixtureHvcC.toHex()
  }

  @Test
  fun `avc built from sets of a high profile gains the chroma and depth bytes`() {
    val sps = hex("67640028acd9407802 27e5c0440000030004000003 00f03c60c658")
    val pps = hex("68ebe3cb22c0")
    val entry = sampleEntryOf(videoTrack("V_MPEG4/ISO/AVC", sets = listOf(sps, pps)), null)
    val avcC = visualChildren(entry).first { it.first == "avcC" }.second
    avcC.toHex().takeLast(8) shouldBe "fdf8f800"
    avcC[0].toInt() shouldBe 1
    avcC[1].toInt() shouldBe 0x64
  }

  private fun avcSets(
    sps: Int,
    pps: Int,
  ): List<ByteArray> =
    List(sps) { byteArrayOf(0x67, 0x42, 0xC0.toByte(), 0x1E, it.toByte()) } +
      List(pps) { byteArrayOf(0x68, 0xCE.toByte(), 0x38, it.toByte()) }

  @Test
  fun `avc takes the most parameter sets its counts can hold`() {
    val entry = sampleEntryOf(videoTrack("V_MPEG4/ISO/AVC", sets = avcSets(31, 255)), null)
    val avcC = visualChildren(entry).first { it.first == "avcC" }.second
    (avcC[5].toInt() and 0x1F) shouldBe 31
  }

  @Test
  fun `avc past 31 SPS or 255 PPS is refused by name`() {
    shouldThrow<MalformedRemux> { sampleEntryOf(videoTrack("V_MPEG4/ISO/AVC", sets = avcSets(32, 1)), null) }
      .reason shouldContain "SPS"
    shouldThrow<MalformedRemux> { sampleEntryOf(videoTrack("V_MPEG4/ISO/AVC", sets = avcSets(1, 256)), null) }
      .reason shouldContain "PPS"
  }

  @Test
  fun `hevc past 65535 sets of one type is refused by name`() {
    val over = setsOf(fixtureHvcC) + List(0x10000) { byteArrayOf(0x44, 0x01, it.toByte()) }

    shouldThrow<MalformedRemux> { hevcConfigOf(over) }.reason shouldContain "HEVC"
    hevcConfigOf(setsOf(fixtureHvcC) + List(0xFFFE) { byteArrayOf(0x44, 0x01, it.toByte()) }).isNotEmpty() shouldBe true
  }

  @Test
  fun `a parameter set longer than its length field is refused`() {
    val long = byteArrayOf(0x67, 0x42, 0xC0.toByte(), 0x1E) + ByteArray(0x10000)

    shouldThrow<MalformedRemux> {
      sampleEntryOf(videoTrack("V_MPEG4/ISO/AVC", sets = listOf(long) + avcSets(0, 1)), null)
    }.reason shouldContain "SPS"
  }

  @Test
  fun `avc without parameter sets is malformed`() {
    shouldThrow<MalformedRemux> { sampleEntryOf(videoTrack("V_MPEG4/ISO/AVC"), null) }
  }

  @Test
  fun `vp9 config reads profile depth chroma and range from the key frame`() {
    val eight = vp9ConfigOf(hex("8249834240"))!!
    eight.profile shouldBe 0
    eight.bitDepth shouldBe 8
    eight.chromaSubsampling shouldBe 1
    eight.isFullRange shouldBe false
    val ten = vp9ConfigOf(hex("9249834228"))!!
    ten.profile shouldBe 2
    ten.bitDepth shouldBe 10
    ten.isFullRange shouldBe true
  }

  @Test
  fun `vp9 config of an inter frame or a cut head is null`() {
    vp9ConfigOf(hex("86")) shouldBe null
    vp9ConfigOf(hex("82498342")) shouldBe null
  }

  @Test
  fun `vp09 entry writes vpcC from the header and the Colour element`() {
    val colour = RemuxColour(1, 1, 1, null, null)
    val track = videoTrack("V_VP9", video = RemuxVideo(1920, 1080, 1920, 1080, colour, null))
    val vpcC = visualChildren(sampleEntryOf(track, hex("8249834240"))).first { it.first == "vpcC" }.second
    vpcC.toHex() shouldBe "01000000" + "00" + "28" + "82" + "010101" + "0000"
  }

  @Test
  fun `vp9 with no key frame header is malformed`() {
    shouldThrow<MalformedRemux> { sampleEntryOf(videoTrack("V_VP9"), null) }
  }

  @Test
  fun `colr and pasp follow the track`() {
    val video = RemuxVideo(640, 480, 853, 480, RemuxColour(9, 16, 9, true, null), null)
    val entry = sampleEntryOf(videoTrack("V_AV1", byteArrayOf(0x81.toByte(), 0, 0, 0), video = video), null)
    val boxes = visualChildren(entry).toMap()
    boxes.getValue("av1C").toHex() shouldBe "81000000"
    boxes.getValue("colr").toHex() shouldBe "6e636c78" + "0009" + "0010" + "0009" + "80"
    boxes.getValue("pasp").toHex() shouldBe "00000355" + "00000280"
  }

  @Test
  fun `a square picture writes no pasp and no colour box`() {
    val entry = sampleEntryOf(videoTrack("V_AV1", byteArrayOf(0x81.toByte(), 0, 0, 0)), null)
    visualChildren(entry).map { it.first } shouldBe listOf("av1C")
  }

  @Test
  fun `a video codec with no mapping is refused by name`() {
    val failure = shouldThrow<RemuxRefusal> { sampleEntryOf(videoTrack("V_THEORA"), null) }
    failure.message!!.contains("V_THEORA") shouldBe true
  }

  @Test
  fun `mpeg4 part 2 writes an esds of the visual object type`() {
    val entry = sampleEntryOf(videoTrack("V_MPEG4/ISO/ASP", byteArrayOf(1, 2, 3)), null)
    val esds = visualChildren(entry).first { it.first == "esds" }.second
    esds.toHex().contains("2011") shouldBe true
  }

  @Test
  fun `ac-3 and e-ac-3 configs come from the first syncframe`() {
    dac3Of(hex("0b770000144 0e100")).toHex() shouldBe "103d40"
    dec3Of(hex("0b77017f34800000")).toHex() shouldBe "0600200400"
  }

  @Test
  fun `ac-3 entry takes its config from the head`() {
    val entry = sampleEntryOf(audioTrack("A_AC3"), hex("0b770000144 0e100"))
    entry.decodeToString(4, 8) shouldBe "ac-3"
    audioChildren(entry).first { it.first == "dac3" }.second.toHex() shouldBe "103d40"
  }

  @Test
  fun `opus dOps takes pre-skip and mapping from OpusHead`() {
    val head = "OpusHead".encodeToByteArray() + hex("0102 3801 80bb0000 0000 00")
    val entry = sampleEntryOf(audioTrack("A_OPUS", head, RemuxAudio(48000.0, 2, null)), null)
    entry.decodeToString(4, 8) shouldBe "Opus"
    audioChildren(entry).first { it.first == "dOps" }.second.toHex() shouldBe "00020138" + "0000bb80" + "0000" + "00"
  }

  @Test
  fun `opus dOps carries the output gain of the OpusHead`() {
    val head = "OpusHead".encodeToByteArray() + hex("0102 3801 80bb0000 0001 00")
    val entry = sampleEntryOf(audioTrack("A_OPUS", head, RemuxAudio(48000.0, 2, null)), null)
    audioChildren(entry).first { it.first == "dOps" }.second.toHex() shouldBe "00020138" + "0000bb80" + "0100" + "00"
    val negative = "OpusHead".encodeToByteArray() + hex("0102 3801 80bb0000 00ff 00")
    audioChildren(sampleEntryOf(audioTrack("A_OPUS", negative, RemuxAudio(48000.0, 2, null)), null))
      .first { it.first == "dOps" }
      .second
      .toHex() shouldBe "00020138" + "0000bb80" + "ff00" + "00"
  }

  @Test
  fun `opus without OpusHead takes pre-skip from the codec delay`() {
    val entry = sampleEntryOf(audioTrack("A_OPUS", delay = 6_500_000, audio = RemuxAudio(48000.0, 1, null)), null)
    audioChildren(entry).first { it.first == "dOps" }.second.toHex() shouldBe "00010138" + "0000bb80" + "0000" + "00"
  }

  @Test
  fun `opus with a mapping table copies it`() {
    val head = "OpusHead".encodeToByteArray() + hex("0106 3801 80bb0000 0000 01 04 02 00 04 01 05 02 03")
    val entry = sampleEntryOf(audioTrack("A_OPUS", head, RemuxAudio(48000.0, 6, null)), null)
    audioChildren(entry).first { it.first == "dOps" }.second.toHex() shouldBe
      "00060138" + "0000bb80" + "0000" + "01" + "0402" + "00040105" + "0203"
  }

  @Test
  fun `flac dfLa drops the marker and keeps the blocks`() {
    val blocks = hex("80000022") + ByteArray(34) { it.toByte() }
    val entry =
      sampleEntryOf(audioTrack("A_FLAC", "fLaC".encodeToByteArray() + blocks, RemuxAudio(44100.0, 2, 24)), null)
    entry.decodeToString(4, 8) shouldBe "fLaC"
    audioChildren(entry).first { it.first == "dfLa" }.second.toHex() shouldBe "00000000" + blocks.toHex()
  }

  @Test
  fun `pcm above 65535 Hz writes a version one entry with the rate in srat`() {
    val entry = sampleEntryOf(audioTrack("A_PCM/INT/LIT", audio = RemuxAudio(96000.0, 2, 24)), null)
    entry.toHex().substring(32, 36) shouldBe "0001"
    entry.toHex().substring(64, 72) shouldBe "bb800000"
    audioChildren(entry).first { it.first == "srat" }.second.toHex() shouldBe "00000000" + "00017700"
    audioChildren(sampleEntryOf(audioTrack("A_PCM/FLOAT/IEEE", audio = RemuxAudio(192000.0, 1, 32)), null))
      .first { it.first == "srat" }
      .second
      .toHex() shouldBe "00000000" + "0002ee00"
  }

  @Test
  fun `pcm at 48000 Hz has no srat`() {
    val entry = sampleEntryOf(audioTrack("A_PCM/INT/LIT", audio = RemuxAudio(48000.0, 2, 16)), null)
    audioChildren(entry).none { it.first == "srat" } shouldBe true
    entry.toHex().substring(32, 36) shouldBe "0000"
  }

  @Test
  fun `pcm writes ipcm or fpcm with a pcmC of its byte order and depth`() {
    val little = sampleEntryOf(audioTrack("A_PCM/INT/LIT", audio = RemuxAudio(48000.0, 2, 24)), null)
    little.decodeToString(4, 8) shouldBe "ipcm"
    audioChildren(little).first { it.first == "pcmC" }.second.toHex() shouldBe "00000000" + "01" + "18"
    val big = sampleEntryOf(audioTrack("A_PCM/INT/BIG", audio = RemuxAudio(48000.0, 2, 16)), null)
    audioChildren(big).first { it.first == "pcmC" }.second.toHex() shouldBe "00000000" + "00" + "10"
    val float = sampleEntryOf(audioTrack("A_PCM/FLOAT/IEEE", audio = RemuxAudio(48000.0, 2, 32)), null)
    float.decodeToString(4, 8) shouldBe "fpcm"
  }

  @Test
  fun `mp3 is a bare dot mp3 entry`() {
    val entry = sampleEntryOf(audioTrack("A_MPEG/L3"), null)
    entry.decodeToString(4, 8) shouldBe ".mp3"
    entry.size shouldBe 8 + 28
  }

  @Test
  fun `aac keeps its AudioSpecificConfig in the esds`() {
    val entry = sampleEntryOf(audioTrack("A_AAC", byteArrayOf(0x12, 0x10)), null)
    entry.decodeToString(4, 8) shouldBe "mp4a"
    audioChildren(entry)
      .first { it.first == "esds" }
      .second
      .toHex()
      .contains("058080800212" + "10") shouldBe true
  }

  @Test
  fun `vorbis keeps a placeholder entry under vorb`() {
    val entry = sampleEntryOf(audioTrack("A_VORBIS", byteArrayOf(2, 3, 4)), null)
    entry.decodeToString(4, 8) shouldBe "vorb"
    audioChildren(entry)
      .first { it.first == "esds" }
      .second
      .toHex()
      .contains("dd15") shouldBe true
  }

  @Test
  fun `a placeholder never takes a fourcc AVFoundation knows`() {
    placeholderFourcc("A_VORBIS") shouldBe "vorb"
    placeholderFourcc("A_ALAC") shouldBe "ala_"
    placeholderFourcc("A_MS/ACM") shouldBe "msac"
    placeholderFourcc("A_X") shouldBe "x___"
  }

  @Test
  fun `a placeholder fourcc is four ASCII bytes whatever the codec id holds`() {
    placeholderFourcc("A_\u00e9\u00e9\u00e9") shouldBe "____"
    placeholderFourcc("A_\u00e9x\u00fcz") shouldBe "xz__"
    sampleEntryOf(audioTrack("A_\u00e9\u00e9\u00e9\u00e9\u00e9"), null).decodeToString(4, 8) shouldBe "____"
  }

  @Test
  fun `a rate past 16 bits is written as zero`() {
    val entry = sampleEntryOf(audioTrack("A_MPEG/L3", audio = RemuxAudio(96000.0, 2, null)), null)
    entry.copyOfRange(8 + 24, 8 + 28).toHex() shouldBe "00000000"
  }
}

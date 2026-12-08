package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.test.WebmAlphaClips
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test

@OptIn(ExperimentalEncodingApi::class)
class WebmAlphaTest {
  @Test
  fun `a tagged vp9 file and the vp9 ramp give vp9 and the vp8 ramp gives vp8`() {
    webmAlphaModeOf(Base64.decode(WebmAlphaClips.TAGGED)) shouldBe CodecKind.Vp9
    webmAlphaModeOf(Base64.decode(WebmAlphaClips.RAMP_VP9)) shouldBe CodecKind.Vp9
    webmAlphaModeOf(Base64.decode(WebmAlphaClips.RAMP_VP8)) shouldBe CodecKind.Vp8
  }

  @Test
  fun `the ranged read gives the same answer as the bytes`() =
    runTest {
      val bytes = Base64.decode(WebmAlphaClips.RAMP_VP8)

      webmAlphaModeOf(
        bytes.size.toLong(),
      ) { start, count -> bytes.copyOfRange(start.toInt(), start.toInt() + count) } shouldBe
        CodecKind.Vp8
    }

  @Test
  fun `a file whose alpha mode is patched to 0 gives null`() {
    val bytes = Base64.decode(WebmAlphaClips.TAGGED)
    val at = bytes.indexOfSequence(byteArrayOf(0x53, 0xC0.toByte(), 0x81.toByte(), 0x01))
    (at >= 0).shouldBeTrue()
    bytes[at + 3] = 0

    webmAlphaModeOf(bytes).shouldBeNull()
  }

  @Test
  fun `a segment of unknown size still finds the track`() {
    val bytes = Base64.decode(WebmAlphaClips.TAGGED)
    val at = bytes.indexOfSequence(byteArrayOf(0x18, 0x53, 0x80.toByte(), 0x67)) + 4
    bytes[at].toInt() shouldBe 1
    for (index in 1..7) bytes[at + index] = 0xFF.toByte()

    webmAlphaModeOf(bytes) shouldBe CodecKind.Vp9
  }

  @Test
  fun `a cluster ahead of the tracks gives null`() {
    webmAlphaModeOf(file(tracks = tracks(), clusterFirst = true)).shouldBeNull()
    webmAlphaModeOf(file(tracks = tracks(), clusterFirst = false)) shouldBe CodecKind.Vp9
  }

  @Test
  fun `a child whose length runs past its parent gives null`() {
    val entry =
      element(
        TRACK_ENTRY,
        element(TRACK_TYPE, byteArrayOf(1)) + element(CODEC_ID, "V_VP9".encodeToByteArray()),
      )
    val lying = element(TRACKS, entry).also { it[TRACKS_HEADER + 1] = 0x8F.toByte() }

    webmAlphaModeOf(file(tracks = lying, clusterFirst = false)).shouldBeNull()
  }

  @Test
  fun `a file with a doc type of neither webm nor matroska and a non video track give null`() {
    webmAlphaModeOf(file(tracks = tracks(), docType = "other", clusterFirst = false)).shouldBeNull()
    webmAlphaModeOf(file(tracks = tracks(type = 2), clusterFirst = false)).shouldBeNull()
    webmAlphaModeOf(file(tracks = tracks(codec = "V_AV1"), clusterFirst = false)).shouldBeNull()
    webmAlphaModeOf(ByteArray(0)).shouldBeNull()
    webmAlphaModeOf(byteArrayOf(0x1A, 0x45, 0xDF.toByte())).shouldBeNull()
  }

  @Test
  fun `an empty track type reads as zero and does not hide a later alpha track`() {
    val empty =
      element(TRACK_ENTRY, element(TRACK_TYPE, ByteArray(0)) + element(CODEC_ID, "A_OPUS".encodeToByteArray()))
    val alpha = tracks()
    val both = element(TRACKS, empty + alpha.copyOfRange(TRACKS_HEADER, alpha.size))

    webmAlphaModeOf(file(tracks = both, clusterFirst = false)) shouldBe CodecKind.Vp9
  }

  @Test
  fun `the key frame bit reads on vp9 profiles 0 2 and 3 and on vp8`() {
    for ((key, inter) in listOf(0x80 to 0x84, 0x90 to 0x94, 0xB0 to 0xB2)) {
      alphaPayloadIsKeyFrame(CodecKind.Vp9, byteArrayOf(key.toByte())).shouldBeTrue()
      alphaPayloadIsKeyFrame(CodecKind.Vp9, byteArrayOf(inter.toByte())).shouldBeFalse()
    }
    alphaPayloadIsKeyFrame(CodecKind.Vp9, byteArrayOf(0x88.toByte())).shouldBeFalse()
    alphaPayloadIsKeyFrame(CodecKind.Vp9, byteArrayOf(0x00)).shouldBeFalse()
    alphaPayloadIsKeyFrame(CodecKind.Vp8, byteArrayOf(0x10)).shouldBeTrue()
    alphaPayloadIsKeyFrame(CodecKind.Vp8, byteArrayOf(0x11)).shouldBeFalse()
    alphaPayloadIsKeyFrame(CodecKind.Vp8, ByteArray(0)).shouldBeFalse()
    alphaPayloadIsKeyFrame(CodecKind.H264, byteArrayOf(0x10)).shouldBeFalse()
  }

  @Test
  fun `the ramp alpha steps stay inside a byte at every frame and mirror top and bottom`() {
    for (frame in 0 until WebmAlphaClips.RAMP_FRAMES) {
      (WebmAlphaClips.alphaAt(frame) in 0..255).shouldBeTrue()
      WebmAlphaClips.alphaAt(frame) + WebmAlphaClips.bottomAlphaAt(frame) shouldBe 255
    }
  }

  private fun tracks(
    type: Int = 1,
    codec: String = "V_VP9",
  ): ByteArray =
    element(
      TRACKS,
      element(
        TRACK_ENTRY,
        element(TRACK_TYPE, byteArrayOf(type.toByte())) +
          element(CODEC_ID, codec.encodeToByteArray()) +
          element(VIDEO, element(ALPHA_MODE, byteArrayOf(1))),
      ),
    )

  private fun file(
    tracks: ByteArray,
    clusterFirst: Boolean,
    docType: String = "webm",
  ): ByteArray {
    val header = element(EBML, element(DOC_TYPE, docType.encodeToByteArray()))
    val cluster = element(CLUSTER, ByteArray(0))
    val segment = element(SEGMENT, if (clusterFirst) cluster + tracks else tracks + cluster)

    return header + segment
  }

  private fun element(
    id: Int,
    payload: ByteArray,
  ): ByteArray {
    val idBytes =
      generateSequence(id) { it ushr 8 }
        .takeWhile { it != 0 }
        .map { it.toByte() }
        .toList()
        .reversed()
    return idBytes.toByteArray() + byteArrayOf((0x80 or payload.size).toByte()) + payload
  }

  private fun ByteArray.indexOfSequence(sequence: ByteArray): Int =
    (0..size - sequence.size).first { at -> sequence.indices.all { this[at + it] == sequence[it] } }

  private companion object {
    const val TRACKS_HEADER = 5
    const val EBML = 0x1A45DFA3
    const val DOC_TYPE = 0x4282
    const val SEGMENT = 0x18538067
    const val TRACKS = 0x1654AE6B
    const val CLUSTER = 0x1F43B675
    const val TRACK_ENTRY = 0xAE
    const val TRACK_TYPE = 0x83
    const val CODEC_ID = 0x86
    const val VIDEO = 0xE0
    const val ALPHA_MODE = 0x53C0
  }
}

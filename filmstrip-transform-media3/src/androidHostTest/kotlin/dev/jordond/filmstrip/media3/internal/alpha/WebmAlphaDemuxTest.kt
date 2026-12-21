package dev.jordond.filmstrip.media3.internal.alpha

import android.net.Uri
import android.text.TextUtils
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.test.WebmAlphaClips
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith

@UnstableApi
@OptIn(ExperimentalEncodingApi::class)
class WebmAlphaDemuxTest {
  @BeforeTest
  fun stubTextUtils() {
    mockkStatic(TextUtils::class)
    every { TextUtils.isEmpty(any()) } answers { firstArg<CharSequence?>().isNullOrEmpty() }
  }

  @AfterTest
  fun unstubTextUtils() {
    unmockkStatic(TextUtils::class)
  }

  @Test
  fun `the vp9 ramp yields thirty payloads a tenth of a second apart with a key every fifth`() {
    val payloads = drain(demux(Base64.decode(WebmAlphaClips.RAMP_VP9), CodecKind.Vp9))

    payloads.size shouldBe WebmAlphaClips.RAMP_FRAMES
    payloads.forEachIndexed { frame, payload ->
      payload.timeUs shouldBe frame * FRAME_US
      payload.isKey shouldBe (frame % WebmAlphaClips.RAMP_KEY_SPACING == 0)
    }
  }

  @Test
  fun `the vp8 ramp yields the same shape`() {
    val payloads = drain(demux(Base64.decode(WebmAlphaClips.RAMP_VP8), CodecKind.Vp8))

    payloads.size shouldBe WebmAlphaClips.RAMP_FRAMES
    payloads.forEachIndexed { frame, payload ->
      payload.timeUs shouldBe frame * FRAME_US
      payload.isKey shouldBe (frame % WebmAlphaClips.RAMP_KEY_SPACING == 0)
    }
  }

  @Test
  fun `a seek to frame 7 starts at the key at frame 5 and a seek back from 22 to 3 starts at 0`() {
    val demux = demux(Base64.decode(WebmAlphaClips.RAMP_VP9), CodecKind.Vp9)

    demux.seekTo(7 * FRAME_US)
    demux.next()!!.timeUs shouldBe 5 * FRAME_US
    demux.seekTo(22 * FRAME_US)
    demux.next()!!.timeUs shouldBe 20 * FRAME_US
    demux.seekTo(3 * FRAME_US)
    demux.next()!!.timeUs shouldBe 0L
  }

  @Test
  fun `a file with no alpha payload yields every frame opaque`() {
    val bytes = Base64.decode(WebmAlphaClips.RAMP_VP9)
    for (at in 0..bytes.size - 3) {
      if (bytes[at] == BLOCK_ADD_ID && bytes[at + 1] == ONE_BYTE_SIZE && bytes[at + 2] == 1.toByte()) bytes[at + 2] = 2
    }

    val payloads = drain(demux(bytes, CodecKind.Vp9))

    payloads.size shouldBe WebmAlphaClips.RAMP_FRAMES
    payloads.all { it.bytes == null } shouldBe true
  }

  @Test
  fun `a seek walks back over many cues to the only alpha key`() {
    val demux = demux(syntheticWebm(frames { if (it == 0) keyPayload() else deltaPayload() }, 5), CodecKind.Vp8)

    demux.seekTo(55 * FRAME_US)

    demux.next()!!.timeUs shouldBe 0L
  }

  @Test
  fun `a seek lands on the nearest alpha key when alpha keys are sparser than cues`() {
    val frames = frames { if (it % 40 == 0) keyPayload() else deltaPayload() }
    val demux = demux(syntheticWebm(frames, 5), CodecKind.Vp8)

    demux.seekTo(55 * FRAME_US)
    demux.next()!!.timeUs shouldBe 40 * FRAME_US
    demux.seekTo(35 * FRAME_US)
    demux.next()!!.timeUs shouldBe 0L
  }

  @Test
  fun `a seek ends when the cues claim each cluster starts before it does`() {
    val frames = frames { if (it == 0) keyPayload() else deltaPayload() }
    val demux = demux(syntheticWebm(frames, 5, cueTimeMs = { if (it == 0L) 0L else it - 1 }), CodecKind.Vp8)

    demux.seekTo(55 * FRAME_US)

    demux.next()!!.timeUs shouldBe 0L
  }

  @Test
  fun `a file whose alpha never has a key frame is refused by the name of its source`() {
    val demux = demux(syntheticWebm(frames { deltaPayload() }, 5), CodecKind.Vp8)

    val failure = assertFailsWith<Media3LoweringFailure> { demux.seekTo(55 * FRAME_US) }

    failure.message shouldContain SOURCE
    failure.message shouldContain "key frame"
  }

  @Test
  fun `a second video track never mixes its payloads into the alpha of the first`() {
    val frames = List(10) { SyntheticFrame(it * 100L, keyPayload()) }

    val payloads = drain(demux(syntheticWebm(frames, 5, secondVideoTrack = true), CodecKind.Vp8))

    payloads.size shouldBe 10
    payloads.all { checkNotNull(it.bytes)[0] == 0.toByte() } shouldBe true
  }

  @Test
  fun `a read on a cancelled thread is refused by the name of its source`() {
    val demux = demux(syntheticWebm(List(10) { SyntheticFrame(it * 100L, keyPayload()) }, 5), CodecKind.Vp8)
    Thread.currentThread().interrupt()

    val failure =
      try {
        assertFailsWith<Media3LoweringFailure> { demux.peek() }
      } finally {
        Thread.interrupted()
      }

    failure.message shouldContain SOURCE
    failure.message shouldContain "cancelled"
  }

  @Test
  fun `the read budget grows with the file and is bounded when its length is unknown`() {
    alphaStepBudget(4956L) shouldBe 4956L + 64L
    (alphaStepBudget(-1L) > alphaStepBudget(1_000_000L)) shouldBe true
  }

  @Test
  fun `a frame without additions in a synthetic file is queued opaque and the rest keep their payload`() {
    val frames = List(10) { SyntheticFrame(it * 100L, if (it == 4) null else keyPayload()) }

    val payloads = drain(demux(syntheticWebm(frames, 5), CodecKind.Vp8))

    payloads.map { it.bytes == null } shouldBe List(10) { it == 4 }
  }

  @Test
  fun `a payload that claims a gigabyte in a small file is refused by the name of its source`() {
    val whole = Base64.decode(WebmAlphaClips.RAMP_VP9)
    val at = indexOfFirstPayload(whole)
    val claim = byteArrayOf(1, 0, 0, 0, 0x40, 0, 0, 0)
    val bytes = whole.copyOfRange(0, at) + claim + whole.copyOfRange(at + claim.size, whole.size)

    val failure = assertFailsWith<Media3LoweringFailure> { demux(bytes, CodecKind.Vp9).seekTo(0) }

    failure.message shouldContain SOURCE
    failure.message shouldContain "claims"
  }

  @Test
  fun `the payload limit grows with the frame and refuses a gigabyte on a small one`() {
    alphaPayloadLimit(WebmAlphaClips.RAMP_WIDTH, WebmAlphaClips.RAMP_HEIGHT) shouldBe
      ALPHA_PAYLOAD_FLOOR_BYTES + 64 * 48 * ALPHA_PAYLOAD_BYTES_PER_TEXEL
    (alphaPayloadLimit(1920, 1080) > alphaPayloadLimit(64, 48)) shouldBe true
    (alphaPayloadLimit(64, 48) < 1L shl 30) shouldBe true
    alphaPayloadLimit(-1, -1) shouldBe ALPHA_PAYLOAD_FLOOR_BYTES
  }

  private fun frames(alpha: (Int) -> ByteArray?): List<SyntheticFrame> =
    List(60) { SyntheticFrame(it * 100L, alpha(it)) }

  private fun indexOfFirstPayload(bytes: ByteArray): Int {
    for (at in 0..bytes.size - 4) {
      if (bytes[at] == BLOCK_ADD_ID && bytes[at + 1] == ONE_BYTE_SIZE && bytes[at + 2] == 1.toByte() &&
        bytes[at + 3] == PAYLOAD_ID
      ) {
        return at + 4
      }
    }
    error("no payload")
  }

  private fun demux(
    bytes: ByteArray,
    codec: CodecKind,
  ): AlphaDemux =
    AlphaDemux(
      DataSource.Factory { ByteArrayDataSource(bytes) },
      mockk<Uri>(relaxed = true),
      WebmAlphaSamples(codec),
      SOURCE,
    )

  private fun drain(demux: AlphaDemux): List<AlphaPayload> = generateSequence { demux.next() }.toList()

  private companion object {
    val BLOCK_ADD_ID = 0xEE.toByte()
    val PAYLOAD_ID = 0xA5.toByte()
    val ONE_BYTE_SIZE = 0x81.toByte()
    const val FRAME_US = 100_000L
    const val SOURCE = "ramp.webm"
  }
}

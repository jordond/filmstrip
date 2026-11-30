package dev.jordond.filmstrip.picture.heif

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.fixtures.box
import dev.jordond.filmstrip.picture.fixtures.bytes
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import kotlin.test.Test

/**
 * Compares the size each coded item of a hand-built HEIC or AVIF declares with the size its parameter set, sequence
 * header or frame header states. Every item of a [TestHeic] declares 64 by 64.
 */
class HeifCodedSizeTest {
  private fun heic(shape: SpsShape): ByteArray = TestHeic(sps = listOf(shape.nal())).bytes()

  private fun coded(
    type: String,
    data: ByteArray,
  ): ByteArray = TestHeic(sps = emptyList(), itemType = type, configuration = AV1C, coded = data).bytes()

  private fun avif(shape: SequenceShape): ByteArray = coded("av01", shape.obu() + STAND_IN_FRAME)

  private fun jpeg(size: Size): ByteArray =
    bytes {
      u16(0xFFD8).u16(0xFFC0).u16(11)
      u8(8).u16(size.height).u16(size.width)
      u8(1).u8(1).u8(0x11).u8(0)
      u16(0xFFD9)
    }

  private fun refusal(
    file: ByteArray,
    item: Int,
    held: String,
  ) {
    val reason = heifCodedSizeRefusal(file).shouldNotBeNull()
    reason shouldContain "coded image $item is declared as 64x64 "
    reason shouldContain "holds $held,"
    reason shouldEndWith "so this overlay picture cannot be drawn."
  }

  @Test
  fun `an item whose parameter set states the size it declares is not refused`() {
    heifCodedSizeRefusal(heic(SpsShape())).shouldBeNull()
    heifCodedSizeRefusal(TestHeic(sps = listOf(SpsShape().nal()), grid = true).bytes()).shouldBeNull()
    heifCodedSizeRefusal(TestHeic(sps = listOf(SpsShape().nal()), alphas = 2).bytes()).shouldBeNull()
    heifCodedSizeRefusal(byteArrayOf(1, 2, 3)).shouldBeNull()
  }

  @Test
  fun `a parameter set stating a larger or a smaller size is refused`() {
    refusal(heic(SpsShape(width = 72, height = 136)), item = 1, held = "72x136")
    refusal(heic(SpsShape(width = 32, height = 16)), item = 1, held = "32x16")
  }

  @Test
  fun `a conformance window that leaves the declared size is not refused`() {
    val windowed = SpsShape(width = 72, height = 80, conformanceWindow = listOf(1, 3, 2, 6))
    spsLayout(unescape(windowed.nal()))?.size shouldBe Size(64, 64)
    heifCodedSizeRefusal(heic(windowed)).shouldBeNull()
    refusal(heic(SpsShape(width = 72, height = 80)), item = 1, held = "72x80")
  }

  @Test
  fun `a size one sample off in either direction is refused`() {
    refusal(heic(SpsShape(chromaFormat = 3, width = 72, conformanceWindow = listOf(0, 7, 0, 0))), 1, "65x64")
    refusal(heic(SpsShape(chromaFormat = 3, conformanceWindow = listOf(0, 0, 1, 0))), 1, "64x63")
  }

  @Test
  fun `a tile in the middle of a grid is refused by its own parameter set`() {
    val other = hvccOf(VPS_NAL, SpsShape(width = 72).nal(), PPS_NAL)
    val file =
      TestHeic(sps = listOf(SpsShape().nal()), grid = true, tiles = mapOf(4 to TestTile(configuration = other)))
    refusal(file.bytes(), item = 4, held = "72x64")
  }

  @Test
  fun `a parameter set carried only in the item data is the one compared`() {
    val file = TestHeic(sps = emptyList(), inBand = SpsShape(height = 72).nal())
    refusal(file.bytes(), item = 1, held = "64x72")
    heifCodedSizeRefusal(TestHeic(sps = emptyList(), inBand = SpsShape().nal()).bytes()).shouldBeNull()
  }

  @Test
  fun `an alpha item is refused by the size it shares with the primary item`() {
    val file = TestHeic(sps = listOf(SpsShape(width = 72).nal()), alphas = 1)
    refusal(file.bytes(), item = 1, held = "72x64")
  }

  @Test
  fun `a reduced still sequence header is compared by its largest frame`() {
    heifCodedSizeRefusal(avif(SequenceShape(maxFrame = Size(64, 64)))).shouldBeNull()
    refusal(avif(SequenceShape(maxFrame = Size(64, 48))), item = 1, held = "64x48")
    refusal(avif(SequenceShape(maxFrame = Size(65, 64))), item = 1, held = "65x64")
  }

  @Test
  fun `a sequence header that leaves the size to its frames is not compared`() {
    heifCodedSizeRefusal(avif(SequenceShape(reduced = false, maxFrame = Size(64, 48)))).shouldBeNull()
  }

  @Test
  fun `a JPEG item is compared by its start of frame`() {
    heifCodedSizeRefusal(coded("jpeg", jpeg(Size(64, 64)))).shouldBeNull()
    refusal(coded("jpeg", jpeg(Size(48, 64))), item = 1, held = "48x64")
  }

  @Test
  fun `an item whose data does not read as far as its size is passed over`() {
    val header = SequenceShape(maxFrame = Size(64, 48)).obu()
    heifCodedSizeRefusal(coded("av01", header.copyOf(3))).shouldBeNull()
    heifCodedSizeRefusal(coded("jpeg", jpeg(Size(48, 64)).copyOf(6))).shouldBeNull()
    heifCodedSizeRefusal(heic(SpsShape(width = 72, nalType = 34))).shouldBeNull()
    heifCodedSizeRefusal(coded("hvc1", ByteArray(0))).shouldBeNull()
  }

  @Test
  fun `a file cut short anywhere never throws`() {
    val whole = TestHeic(sps = listOf(SpsShape(width = 72).nal()), grid = true, alphas = 1).bytes()
    for (length in whole.indices) {
      withClue("cut to $length bytes") { heifCodedSizeRefusal(whole.copyOf(length)) }
    }
  }

  private companion object {
    val AV1C = box("av1C", byteArrayOf(0x81.toByte(), 0, 0x0C, 0))
  }
}

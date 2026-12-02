package dev.jordond.filmstrip.test

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.test.assertFailsWith

class YcbcrSamplesTest {
  private fun decode(
    matrix: Int,
    fullRange: Boolean,
    primaries: Int = BT709_PRIMARIES,
    transfer: Int = SRGB_TRANSFER,
  ): List<Int> = ycbcrToRgb(128, 96, 176, matrix, primaries, transfer, fullRange).toList()

  private fun bt709(
    y: Int,
    cb: Int,
    cr: Int,
    fullRange: Boolean,
    bitDepth: Int = 8,
  ): List<Int> = ycbcrToRgb(y, cb, cr, BT709, BT709_PRIMARIES, SRGB_TRANSFER, fullRange, bitDepth).toList()

  @Test
  fun identityPutsGreenInLumaAndScalesEveryPlaneAsLuma() {
    decode(0, fullRange = true) shouldBe listOf(176, 128, 96)
    decode(0, fullRange = false) shouldBe listOf(186, 130, 93)
  }

  @Test
  fun bt709() {
    decode(1, fullRange = true) shouldBe listOf(204, 112, 69)
    decode(1, fullRange = false) shouldBe listOf(216, 112, 63)
  }

  @Test
  fun fcc() {
    decode(4, fullRange = true) shouldBe listOf(195, 104, 71)
    decode(4, fullRange = false) shouldBe listOf(207, 104, 66)
  }

  @Test
  fun bt601ForFiveSixAndUnspecified() {
    for (matrix in listOf(2, 5, 6)) {
      withClue("matrix $matrix") { decode(matrix, fullRange = true) shouldBe listOf(195, 105, 71) }
      withClue("matrix $matrix") { decode(matrix, fullRange = false) shouldBe listOf(207, 104, 66) }
    }
  }

  @Test
  fun smpte240m() {
    decode(7, fullRange = true) shouldBe listOf(204, 112, 70)
    decode(7, fullRange = false) shouldBe listOf(217, 113, 64)
  }

  @Test
  fun yCgCoScalesItsChromaAsLuma() {
    decode(8, fullRange = true) shouldBe listOf(208, 96, 112)
    decode(8, fullRange = false) shouldBe listOf(224, 93, 112)
  }

  @Test
  fun bt2020NonConstantLuminance() {
    decode(9, fullRange = true) shouldBe listOf(199, 106, 68)
    decode(9, fullRange = false) shouldBe listOf(211, 105, 62)
  }

  @Test
  fun bt2020ConstantLuminanceTakesItsTransfersCurve() {
    decode(10, fullRange = true, BT2020_PRIMARIES, BT2020_TRANSFER) shouldBe listOf(176, 109, 66)
    decode(10, fullRange = false, BT2020_PRIMARIES, BT2020_TRANSFER) shouldBe listOf(185, 107, 60)
  }

  @Test
  fun chromaticityDerivedMatricesReadAsTheNamedOneTheirPrimariesGive() {
    for (fullRange in listOf(true, false)) {
      withClue("full $fullRange") { decode(12, fullRange) shouldBe decode(1, fullRange) }
      withClue("full $fullRange") {
        decode(12, fullRange, BT2020_PRIMARIES, BT2020_TRANSFER) shouldBe
          decode(9, fullRange, BT2020_PRIMARIES, BT2020_TRANSFER)
      }
      withClue("full $fullRange") {
        decode(13, fullRange, BT2020_PRIMARIES, BT2020_TRANSFER) shouldBe
          decode(10, fullRange, BT2020_PRIMARIES, BT2020_TRANSFER)
      }
    }
  }

  @Test
  fun tenBitSamplesScaleTheirRanges() {
    bt709(512, 384, 704, fullRange = false, bitDepth = 10) shouldBe listOf(216, 112, 63)
    bt709(512, 384, 704, fullRange = true, bitDepth = 10) shouldBe listOf(203, 111, 68)
  }

  @Test
  fun samplesPastTheRangeClipToItsEnds() {
    bt709(0, 128, 128, fullRange = false) shouldBe listOf(0, 0, 0)
    bt709(255, 128, 128, fullRange = false) shouldBe listOf(255, 255, 255)
  }

  @Test
  fun matricesCoreRefusesAndOddBitDepthsThrow() {
    for (matrix in listOf(3, 11, 14, 15, 255)) {
      assertFailsWith<IllegalArgumentException>("matrix $matrix") { decode(matrix, fullRange = true) }
    }
    assertFailsWith<IllegalArgumentException> { decode(12, fullRange = true, primaries = UNSPECIFIED) }
    assertFailsWith<IllegalArgumentException> { decode(10, fullRange = true, BT2020_PRIMARIES, PQ_TRANSFER) }
    assertFailsWith<IllegalArgumentException> { bt709(128, 128, 128, fullRange = true, bitDepth = 7) }
  }

  private companion object {
    const val BT709 = 1
    const val UNSPECIFIED = 2
    const val BT709_PRIMARIES = 1
    const val BT2020_PRIMARIES = 9
    const val SRGB_TRANSFER = 13
    const val BT2020_TRANSFER = 14
    const val PQ_TRANSFER = 16
  }
}

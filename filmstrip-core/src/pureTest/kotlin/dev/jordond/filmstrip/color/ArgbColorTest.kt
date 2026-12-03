package dev.jordond.filmstrip.color

import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.test.assertFailsWith

class ArgbColorTest {
  @Test
  fun aLongLiteralIsTheSameColourAsItsIntForm() {
    ArgbColor(0xFF1E90FF) shouldBe ArgbColor(0xFF1E90FF.toInt())
  }

  @Test
  fun aHalfAlphaMidGreyReadsBackEachChannel() {
    val grey = ArgbColor(0x80808080)

    grey.alpha shouldBe 128
    grey.red shouldBe 128
    grey.green shouldBe 128
    grey.blue shouldBe 128
  }

  @Test
  fun eachChannelReadsItsOwnByte() {
    val color = ArgbColor(0x40C08020)

    listOf(color.alpha, color.red, color.green, color.blue) shouldBe listOf(0x40, 0xC0, 0x80, 0x20)
  }

  @Test
  fun thePresetsAreTheirPackedValues() {
    ArgbColor.Black.argb shouldBe 0xFF000000.toInt()
    ArgbColor.White.argb shouldBe 0xFFFFFFFF.toInt()
    ArgbColor.Transparent.argb shouldBe 0
  }

  @Test
  fun aColourPrintsAsEightHexDigits() {
    ArgbColor(0x0A1E90FF).toString() shouldBe "#0a1e90ff"
  }

  @Test
  fun aMidColourLandsWhereItsChannelsDo() {
    val color = ArgbColor(0xFF308020)

    authoredHdrNits(color) shouldBe authoredHdrNits(0x30 / 255f, 0x80 / 255f, 0x20 / 255f)
  }

  @Test
  fun aLongPastThirtyTwoBitsIsRefused() {
    assertFailsWith<IllegalArgumentException> { ArgbColor(0x1_FF1E_90FFL) }
    assertFailsWith<IllegalArgumentException> { ArgbColor(-1L) }
  }

  @Test
  fun theTopOfTheLongRangeIsOpaqueWhite() {
    ArgbColor(0xFFFFFFFFL) shouldBe ArgbColor.White
  }
}

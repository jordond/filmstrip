package dev.jordond.filmstrip.media

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test
import kotlin.test.assertFailsWith

class FrameRateTest {
  @Test
  fun `a rate holds its reduced parts`() {
    FrameRate.of(60, 2).numerator shouldBe 30
    FrameRate.of(60, 2).denominator shouldBe 1
    FrameRate.of(48000, 2002).numerator shouldBe 24000
    FrameRate.of(48000, 2002).denominator shouldBe 1001
  }

  @Test
  fun `two spellings of one rate are equal`() {
    FrameRate.of(60, 2) shouldBe FrameRate.of(30)
    FrameRate.of(60, 2).hashCode() shouldBe FrameRate.of(30).hashCode()
    FrameRate.ntsc(30) shouldBe FrameRate.of(30000, 1001)
    FrameRate.ntsc(30) shouldNotBe FrameRate.of(30)
  }

  @Test
  fun `an ntsc rate sits a thousandth under its nominal one`() {
    FrameRate.ntsc(24).toDouble() shouldBe 24000.0 / 1001
    FrameRate.ntsc(60).numerator shouldBe 60000
    FrameRate.ntsc(60).denominator shouldBe 1001
  }

  @Test
  fun `a rate reads as frames per second`() {
    FrameRate.of(25, 2).toDouble() shouldBe 12.5
    FrameRate.of(30).toString() shouldBe "30 fps"
    FrameRate.ntsc(30).toString() shouldBe "30000/1001 fps"
  }

  @Test
  fun `a part at or below zero is refused`() {
    listOf(0 to 1, -30 to 1, 30 to 0, 30 to -1).forEach { (numerator, denominator) ->
      assertFailsWith<IllegalArgumentException> { FrameRate.of(numerator, denominator) }
    }
    assertFailsWith<IllegalArgumentException> { FrameRate.ntsc(0) }
    assertFailsWith<IllegalArgumentException> { FrameRate.ntsc(Int.MAX_VALUE) }
  }
}

package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.media.FrameRate
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class FrameRateSnapTest {
  @Test
  fun `a measurement close to an ntsc rate lands on it`() {
    frameRateOf(29.97) shouldBe FrameRate.ntsc(30)
    frameRateOf(29.970030) shouldBe FrameRate.ntsc(30)
    frameRateOf(29.97f.toDouble()) shouldBe FrameRate.ntsc(30)
    frameRateOf(23.976) shouldBe FrameRate.ntsc(24)
    frameRateOf(59.94) shouldBe FrameRate.ntsc(60)
  }

  @Test
  fun `a measurement close to a whole rate lands on it`() {
    frameRateOf(30.0) shouldBe FrameRate.of(30)
    frameRateOf(25.0) shouldBe FrameRate.of(25)
    frameRateOf(30.004) shouldBe FrameRate.of(30)
  }

  // 29.87 is 0.1 from 29.97 and 0.13 from 30, so a nearest-rational rule would pick the NTSC rate.
  @Test
  fun `a measurement near neither lands on the nearest whole rate`() {
    frameRateOf(29.87) shouldBe FrameRate.of(30)
    frameRateOf(27.5) shouldBe FrameRate.of(28)
    frameRateOf(12.3) shouldBe FrameRate.of(12)
  }

  @Test
  fun `a measurement with no whole frame a second has no rate`() {
    frameRateOf(0.0).shouldBeNull()
    frameRateOf(-29.97).shouldBeNull()
    frameRateOf(0.2).shouldBeNull()
    frameRateOf(Double.NaN).shouldBeNull()
    frameRateOf(Double.POSITIVE_INFINITY).shouldBeNull()
  }
}

package dev.jordond.filmstrip.media.remux

import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.test.assertFailsWith

class TicksTest {
  @Test
  fun `nanoseconds round to the nearest tick`() {
    nanosToTicks(13_000_000, 1000) shouldBe 13
    nanosToTicks(13_499_999, 1000) shouldBe 13
    nanosToTicks(13_500_000, 1000) shouldBe 14
    nanosToTicks(13_541_666, 1000) shouldBe 14
    nanosToTicks(6_500_000, 1000) shouldBe 7
  }

  @Test
  fun `a negative time rounds like a positive one`() {
    nanosToTicks(-13_541_666, 1000) shouldBe -14
    nanosToTicks(-13_499_999, 1000) shouldBe -13
  }

  @Test
  fun `a fine clock keeps whole seconds exact`() {
    nanosToTicks(3_000_000_000L, 1_000_000_000L) shouldBe 3_000_000_000L
    nanosToTicks(1_500_000_000L, 90_000) shouldBe 135_000
  }

  @Test
  fun `a time past what the clock can count is refused`() {
    assertFailsWith<MalformedRemux> { nanosToTicks(Long.MAX_VALUE, 1_000_000_000L) }
    assertFailsWith<MalformedRemux> { nanosToTicks(Long.MIN_VALUE, 1000) }
  }

  @Test
  fun `a division rounds to the nearest whole number`() {
    divideNearest(7, 2) shouldBe 4
    divideNearest(10, 3) shouldBe 3
    divideNearest(11, 3) shouldBe 4
  }
}

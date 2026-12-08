package dev.jordond.filmstrip.media.remux

import io.kotest.matchers.shouldBe
import kotlin.test.Test

class DecodeTimesTest {
  private fun presented(times: DecodeTimes) = times.decode.indices.map { times.decode[it] + times.offsets[it] }

  @Test
  fun `no reordering has no shift and no offsets`() {
    val times = decodeTimesOf(longArrayOf(10, 20, 30, 40))
    times.shift shouldBe 0L
    times.decode.toList() shouldBe listOf(0L, 10L, 20L, 30L)
    times.offsets.toList() shouldBe listOf(0L, 0L, 0L, 0L)
  }

  @Test
  fun `a depth of one shifts by one frame`() {
    val times = decodeTimesOf(longArrayOf(0, 3, 1, 2))
    times.shift shouldBe 1L
    times.decode.toList() shouldBe listOf(0L, 1L, 2L, 3L)
    times.offsets.toList() shouldBe listOf(1L, 3L, 0L, 0L)
  }

  @Test
  fun `a depth of two shifts by two frames`() {
    val times = decodeTimesOf(longArrayOf(2, 6, 4, 3, 5, 1, 0).let { longArrayOf(0, 3, 1, 2, 6, 4, 5) })
    times.shift shouldBe 1L
    longArrayOf(0, 4, 2, 1, 3).let { decodeTimesOf(it).shift } shouldBe 2L
  }

  @Test
  fun `uneven deltas keep every presentation time`() {
    val pts = longArrayOf(100, 187, 120, 151)
    val times = decodeTimesOf(pts)
    times.offsets.all { it >= 0 } shouldBe true
    presented(times) shouldBe pts.map { it - 100 + times.shift }
    times.decode.toList() shouldBe listOf(0L, 20L, 51L, 87L)
  }

  @Test
  fun `a stream that starts below zero is counted from its first time`() {
    val times = decodeTimesOf(longArrayOf(-30, -10, -20))
    times.decode.toList() shouldBe listOf(0L, 10L, 20L)
    times.shift shouldBe 10L
    presented(times) shouldBe listOf(10L, 30L, 20L)
  }

  @Test
  fun `an empty list gives nothing`() {
    decodeTimesOf(LongArray(0)).decode.size shouldBe 0
  }
}

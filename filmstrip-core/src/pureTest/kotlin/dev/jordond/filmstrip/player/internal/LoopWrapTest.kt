package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class LoopWrapTest {
  private val lastSlot = outputSlotOf(LENGTH, FrameRate.of(RATE)) - 1

  @Test
  fun `a range inside the composition wraps after the last slot it covers`() {
    loopWrapOf(TimeRange.of(ROUNDS_DOWN, 1550.milliseconds), LENGTH, FrameRate.of(RATE))
      .shouldWrap(at = 1560.milliseconds, firstSlot = 13, lastSlot = 38, reachesEnd = false)
    loopWrapOf(TimeRange.of(ROUNDS_UP, 1530.milliseconds), LENGTH, FrameRate.of(RATE))
      .shouldWrap(at = 1520.milliseconds, firstSlot = 14, lastSlot = 37, reachesEnd = false)
  }

  @Test
  fun `a range ending inside a slot wraps where the slot after its last one starts`() {
    val next = outputSlotTime(28, FrameRate.of(VIDEO_RATE))

    loopWrapOf(TimeRange.of(LOOP_FROM, 920.milliseconds), LENGTH, FrameRate.of(VIDEO_RATE))
      .shouldWrap(at = next, firstSlot = 9, lastSlot = 27, reachesEnd = false)
    loopWrapOf(TimeRange.of(LOOP_FROM, 945.milliseconds), LENGTH, FrameRate.of(VIDEO_RATE))
      .shouldWrap(at = next, firstSlot = 9, lastSlot = 27, reachesEnd = false)
  }

  @Test
  fun `a range with no end runs to the composition's last slot and reaches its end`() {
    loopWrapOf(TimeRange.from(ROUNDS_UP), LENGTH, FrameRate.of(RATE))
      .shouldWrap(at = LENGTH, firstSlot = 14, lastSlot = lastSlot, reachesEnd = true)
  }

  @Test
  fun `a range ending on the duration reaches the composition's end`() {
    loopWrapOf(TimeRange.of(ROUNDS_UP, LENGTH), LENGTH, FrameRate.of(RATE))
      .shouldWrap(at = LENGTH, firstSlot = 14, lastSlot = lastSlot, reachesEnd = true)
  }

  @Test
  fun `a range ending past the duration is held to it`() {
    loopWrapOf(TimeRange.of(ROUNDS_UP, 3060.milliseconds), LENGTH, FrameRate.of(RATE))
      .shouldWrap(at = LENGTH, firstSlot = 14, lastSlot = lastSlot, reachesEnd = true)
    loopWrapOf(TimeRange.of(ROUNDS_UP, 5.seconds), LENGTH, FrameRate.of(RATE))
      .shouldWrap(at = LENGTH, firstSlot = 14, lastSlot = lastSlot, reachesEnd = true)
  }

  @Test
  fun `a range ending a fraction short of the duration reaches the end when its last slot is the composition's`() {
    loopWrapOf(TimeRange.of(ROUNDS_UP, 3020.milliseconds), LENGTH, FrameRate.of(RATE))
      .shouldWrap(at = LENGTH, firstSlot = 14, lastSlot = lastSlot, reachesEnd = true)
    loopWrapOf(TimeRange.of(ROUNDS_UP, 2990.milliseconds), LENGTH, FrameRate.of(RATE))
      .shouldWrap(
        at = outputSlotTime(lastSlot, FrameRate.of(RATE)),
        firstSlot = 14,
        lastSlot = lastSlot - 1,
        reachesEnd = false,
      )
  }

  @Test
  fun `a range too narrow to cover a slot loops on the slot its start lands on`() {
    loopWrapOf(TimeRange.of(1000.milliseconds, 1010.milliseconds), LENGTH, FrameRate.of(RATE))
      .shouldWrap(at = 1040.milliseconds, firstSlot = 25, lastSlot = 25, reachesEnd = false)
  }

  @Test
  fun `a range starting at or past the duration has nothing to loop`() {
    loopWrapOf(TimeRange.from(LENGTH), LENGTH, FrameRate.of(RATE)) shouldBe null
    loopWrapOf(TimeRange.of(LENGTH, 4.seconds), LENGTH, FrameRate.of(RATE)) shouldBe null
    loopWrapOf(TimeRange.from(5.seconds), LENGTH, FrameRate.of(RATE)) shouldBe null
  }

  @Test
  fun `a range starting inside the last slot loops it only when its start lands on it`() {
    loopWrapOf(TimeRange.from(3025.milliseconds), LENGTH, FrameRate.of(RATE)) shouldBe null
    loopWrapOf(TimeRange.from(3015.milliseconds), LENGTH, FrameRate.of(RATE))
      .shouldWrap(at = LENGTH, firstSlot = lastSlot, lastSlot = lastSlot, reachesEnd = true)
  }

  @Test
  fun `a range ending on a slot's own time stops on the slot before it`() {
    val range = TimeRange.of(outputSlotTime(4, FrameRate.of(VIDEO_RATE)), outputSlotTime(10, FrameRate.of(VIDEO_RATE)))

    loopWrapOf(range, LENGTH, FrameRate.of(VIDEO_RATE))
      .shouldWrap(at = outputSlotTime(10, FrameRate.of(VIDEO_RATE)), firstSlot = 4, lastSlot = 9, reachesEnd = false)
  }

  @Test
  fun `an empty composition has nothing to loop`() {
    loopWrapOf(TimeRange.from(Duration.ZERO), Duration.ZERO, FrameRate.of(RATE)) shouldBe null
  }

  private fun LoopWrap?.shouldWrap(
    at: Duration,
    firstSlot: Long,
    lastSlot: Long,
    reachesEnd: Boolean,
  ) {
    val wrap = shouldNotBeNull()
    wrap.at shouldBe at
    wrap.firstSlot shouldBe firstSlot
    wrap.lastSlot shouldBe lastSlot
    wrap.reachesEnd shouldBe reachesEnd
  }

  private companion object {
    const val RATE = 25
    const val VIDEO_RATE = 30
    val LENGTH: Duration = 3030.milliseconds

    val ROUNDS_DOWN: Duration = 530.milliseconds
    val ROUNDS_UP: Duration = 550.milliseconds

    val LOOP_FROM: Duration = 300.milliseconds
  }
}

package dev.jordond.filmstrip.media3.internal

import dev.jordond.filmstrip.media3.internal.bounds.sortDistinctInPlace
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

class PackedFramesTest {
  @Test
  fun `samples read out of order come back sorted with each one once`() {
    longArrayOf(40L, 0L, 20L, 20L, 60L, 40L, 80L).sortDistinctInPlace().toList() shouldBe listOf(0L, 20L, 40L, 60L, 80L)
  }

  @Test
  fun `a builder keeps every value past its first growth`() {
    val builder = LongArrayBuilder()
    (0L..<100L).forEach(builder::add)
    builder.setLast(1_000L)

    builder.build().toList() shouldBe (0L..<99L).toList() + 1_000L
  }

  @Test
  fun `a slot pace hands out one list of shown frames however often it is read`() {
    val pace = SlotPace(framesOf(written = longArrayOf(0L, 33_333L, 66_667L)), UNIT_SPEED_STEPS)

    pace.shown shouldBeSameInstanceAs pace.shown
    pace.shown[1] shouldBe (33_333L.microseconds to 33_000L.microseconds)
  }

  @Test
  fun `a clock reads its times straight off the frames a pace shows`() {
    val pace = SlotPace(framesOf(written = longArrayOf(0L, 33_333L, 66_667L)), UNIT_SPEED_STEPS)
    val clock = CompositionClock(Duration.ZERO, UNIT_SPEED_STEPS, pace.shown)

    clock.compositionTimeOf(33_000L.microseconds) shouldBe 33_333L.microseconds
    clock.itemTimeUsOf(66_667L) shouldBe 66_000L
  }

  @Test
  fun `a lead moves every frame but the first and keeps the frames packed`() {
    val led = framesOf(written = longArrayOf(0L, 33_333L, 66_667L)).leading(500L)

    led.writtenUs shouldBe listOf(0L, 33_833L, 67_167L)
    led.outputsUs shouldBe listOf(0L, 33_833L, 67_167L)
    led.positionsUs shouldBe listOf(0L, 33_000L, 66_000L)
    led.shown.shouldBeInstanceOf<MicrosPairs>()
    led.repeatsUs shouldBe mapOf(33_833L to listOf(50_500L))
  }

  private fun framesOf(written: LongArray): ShownFrames {
    val positions = LongArray(written.size) { it * 33_000L }
    return ShownFrames(
      opens = Duration.ZERO,
      closes = 99_000L.microseconds,
      inputsUs = MicrosList(positions),
      outputsUs = MicrosList(written),
      lengthUs = 100_000L,
      shown = MicrosPairs(written, positions),
      repeatsUs = mapOf(33_333L to MicrosList(longArrayOf(50_000L))),
    )
  }
}

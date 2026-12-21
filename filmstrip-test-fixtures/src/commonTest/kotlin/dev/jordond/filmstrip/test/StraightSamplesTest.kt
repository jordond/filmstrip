package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.media.HdrTransfer
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertFailsWith

class StraightSamplesTest {
  @Test
  fun aSixteenBitStoreIsOneSampleOverTheAlpha() {
    straightSampleTolerance(0xFF) shouldBe 1f
    straightSampleTolerance(0x80) shouldBe 255f / 0x80
    straightSampleTolerance(0x40) shouldBe 255f / 0x40
    straightSampleTolerance(1) shouldBe 255f
  }

  @Test
  fun holdsEveryColorASixteenBitStoreReadsBack() {
    for (alpha in 1..MAX_CODE) {
      val tolerance = straightSampleTolerance(alpha)
      for (straight in STRAIGHTS) {
        val error = abs(sixteenBitRead(straight, alpha) - straight)
        withClue("$straight at alpha $alpha read $error samples off, past $tolerance") {
          (error <= tolerance) shouldBe true
        }
      }
    }
  }

  @Test
  fun turnsAwayAnEightBitStore() {
    for ((code, alpha) in MIDDLE_POINTS) {
      val error = abs(eightBitRead(code, alpha) - sampleOfCode(code))
      withClue("code $code at alpha $alpha read only $error samples off") {
        (error > straightSampleTolerance(alpha)) shouldBe true
      }
    }
  }

  @Test
  fun widensACodeToItsSample() {
    sampleOfCode(0) shouldBe 0
    sampleOfCode(0x80) shouldBe 0x8080
    sampleOfCode(MAX_CODE) shouldBe MAX_SAMPLE
    assertFailsWith<IllegalArgumentException> { sampleOfCode(-1) }
    assertFailsWith<IllegalArgumentException> { sampleOfCode(MAX_CODE + 1) }
  }

  @Test
  fun refusesAnAlphaWithNoColor() {
    assertFailsWith<IllegalArgumentException> { straightSampleTolerance(0) }
    assertFailsWith<IllegalArgumentException> { straightSampleTolerance(MAX_CODE + 1) }
  }

  @Test
  fun holdsTheSignalOfEverySampleInsideTheSampleBound() {
    for (transfer in HdrTransfer.entries) {
      for ((code, alpha) in MIDDLE_POINTS) {
        val straight = sampleOfCode(code)
        val reach = straightSampleTolerance(alpha).toInt()
        val bound = straightSignalTolerance(alpha, code, transfer)
        val authored = greySignal(straight.toFloat(), transfer)
        for (sample in straight - reach..straight + reach) {
          val moved = signalMove(greySignal(sample.toFloat(), transfer), authored)
          withClue("$transfer sample $sample of code $code moved $moved past $bound") { (moved <= bound) shouldBe true }
        }
      }
    }
  }

  @Test
  fun turnsAwayTheSignalOfASampleJustPastTheSampleBound() {
    for (transfer in HdrTransfer.entries) {
      for ((code, alpha) in MIDDLE_POINTS) {
        val straight = sampleOfCode(code)
        val past = straightSampleTolerance(alpha).toInt() + 1
        val bound = straightSignalTolerance(alpha, code, transfer)
        val authored = greySignal(straight.toFloat(), transfer)
        val below = signalMove(greySignal((straight - past).toFloat(), transfer), authored)
        val above = signalMove(greySignal((straight + past).toFloat(), transfer), authored)
        withClue("$transfer code $code moved $below and $above $past samples out, inside $bound") {
          (maxOf(below, above) > bound) shouldBe true
        }
      }
    }
  }

  @Test
  fun widensTheSignalBoundAsTheAlphaFalls() {
    for (transfer in HdrTransfer.entries) {
      val bounds = listOf(0xFF, 0x80, 0x40).map { straightSignalTolerance(it, 0x80, transfer) }
      withClue("$transfer bounds $bounds") { bounds.zipWithNext().all { (high, low) -> high < low } shouldBe true }
      withClue("$transfer bounds $bounds") { (bounds.first() > 0f) shouldBe true }
    }
  }

  @Test
  fun refusesASignalBoundForAnAlphaWithNoColorOrACodeOutOfRange() {
    for (transfer in HdrTransfer.entries) {
      assertFailsWith<IllegalArgumentException> { straightSignalTolerance(0, 0x80, transfer) }
      assertFailsWith<IllegalArgumentException> { straightSignalTolerance(MAX_CODE, MAX_CODE + 1, transfer) }
    }
  }

  private fun signalMove(
    signal: FloatArray,
    authored: FloatArray,
  ): Float = signal.indices.maxOf { abs(signal[it] - authored[it]) }

  private fun sixteenBitRead(
    straight: Int,
    alpha: Int,
  ): Float {
    val wideAlpha = sampleOfCode(alpha)
    val stored = (straight.toDouble() * wideAlpha / MAX_SAMPLE).roundToLong()
    return (stored.toDouble() * MAX_SAMPLE / wideAlpha).roundToLong().toFloat()
  }

  private fun eightBitRead(
    code: Int,
    alpha: Int,
  ): Float {
    val stored = (code.toDouble() * alpha / MAX_CODE).roundToLong()
    return (stored.toDouble() * MAX_CODE / alpha * sampleOfCode(1)).toFloat()
  }

  private companion object {
    const val MAX_CODE = 255
    const val MAX_SAMPLE = 65535

    val MIDDLE_POINTS = listOf(0x80 to 0x80, 0xC8 to 0x40)

    val STRAIGHTS = (0..MAX_CODE).map(::sampleOfCode) + (1..MAX_SAMPLE step 997)
  }
}

package dev.jordond.filmstrip.transform.internal.resolve

import dev.jordond.filmstrip.edit.AudioCrossfade
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

class ResolvedGainStepTest {
  private val length = 1.seconds
  private val middle = length / 2
  private val rising = crossfadeGainOf(AudioCrossfade.Cut, length, rising = true)
  private val falling = crossfadeGainOf(AudioCrossfade.Cut, length, rising = false)
  private val ramp = ResolvedGain(listOf(GainSegment(Duration.ZERO, length, 0.5f, 1f)))
  private val level = ResolvedGain.constant(0.5f, Duration.ZERO, length)

  @Test
  fun `a falling step times a ramp reads the earlier side before it and zero at it`() {
    val product = falling * ramp

    product.gainAt(middle - 1.nanoseconds) shouldBe ramp.gainAt(middle).plusOrMinus(TOLERANCE)
    product.gainAt(middle) shouldBe 0f
    product.gainAt(length) shouldBe 0f
  }

  @Test
  fun `a rising step times a ramp reads zero before it and the ramp at it`() {
    val product = rising * ramp

    product.gainAt(middle - 1.nanoseconds) shouldBe 0f
    product.gainAt(middle) shouldBe ramp.gainAt(middle)
    product.gainAt(length) shouldBe 1f
  }

  @Test
  fun `a step times a flat level reads each side exactly`() {
    val fell = falling * level
    val rose = rising * level

    fell.gainAt(middle - 1.nanoseconds) shouldBe 0.5f
    fell.gainAt(middle) shouldBe 0f
    rose.gainAt(middle - 1.nanoseconds) shouldBe 0f
    rose.gainAt(middle) shouldBe 0.5f
  }

  @Test
  fun `the order of the product does not move the step`() {
    val product = ramp * falling

    product.gainAt(middle - 1.nanoseconds) shouldBe ramp.gainAt(middle).plusOrMinus(TOLERANCE)
    product.gainAt(middle) shouldBe 0f
    (level * rising).gainAt(middle) shouldBe 0.5f
  }

  @Test
  fun `a step stays a step across a product of two steps`() {
    val product = falling * rising

    product.gainAt(middle - 1.nanoseconds) shouldBe 0f
    product.gainAt(middle) shouldBe 0f
  }

  @Test
  fun `a window cut across a step keeps the step`() {
    val cut = falling.window(length / 4, length / 2)

    cut.gainAt(length / 4 - 1.nanoseconds) shouldBe 1f
    cut.gainAt(length / 4) shouldBe 0f
  }

  @Test
  fun `a window ending on a step reads the earlier side at its end`() {
    val cut = falling.window(Duration.ZERO, middle)

    cut.gainAt(middle) shouldBe 1f
  }

  @Test
  fun `a product with no step is unchanged by the fold`() {
    val product = ramp * ResolvedGain(listOf(GainSegment(Duration.ZERO, length, 1f, 0f)))

    product.gainAt(middle) shouldBe (0.75f * 0.5f).plusOrMinus(ResolvedGain.PRODUCT_TOLERANCE)
  }

  private companion object {
    const val TOLERANCE = 1e-6f
  }
}

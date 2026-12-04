package dev.jordond.filmstrip.effects.filters.vhs

import dev.jordond.filmstrip.edit.EffectsBuilder
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effects.filters.tape.TapePictureParams
import dev.jordond.filmstrip.effects.filters.tape.TapePictureSignal
import dev.jordond.filmstrip.effects.filters.tape.TapeSettle
import dev.jordond.filmstrip.motion.Easing
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What a [Vhs] declares to the planner.
 */
class VhsTest {
  @Test
  fun `declares its place beneath overlays and that it needs SDR`() {
    val vhs = Vhs(intensity = 0.5f)

    vhs.stage shouldBe EffectStage.Composite
    vhs.beneathOverlays shouldBe true
    vhs.requiresSdr shouldBe true
  }

  @Test
  fun `is inert at zero intensity and not at a half`() {
    Vhs(intensity = 0f).isInert shouldBe true
    Vhs(intensity = 0.5f).isInert shouldBe false
  }

  @Test
  fun `compares by value`() {
    Vhs(intensity = 0.5f, tape = TapeSpeed.LP) shouldBe Vhs(intensity = 0.5f, tape = TapeSpeed.LP)
  }

  @Test
  fun `refuses an intensity out of range`() {
    shouldThrow<IllegalArgumentException> { Vhs(intensity = 1.5f) }
  }

  @Test
  fun `refuses a snow out of range and takes its ends`() {
    shouldThrow<IllegalArgumentException> { Vhs(snow = -0.1f) }
    shouldThrow<IllegalArgumentException> { Vhs(snow = 1.1f) }
    Vhs(snow = 0f).snow shouldBe 0f
    Vhs(snow = 1f).snow shouldBe 1f
  }

  @Test
  fun `snow follows the strength the look has`() {
    val vhs = Vhs(intensity = 0.8f, snow = 0.6f)

    TapePictureParams.of(vhs).snow shouldBe (0.6 * 0.8f.toDouble() plusOrMinus 1e-9)
    vhs.pictureParams(0.5, Duration.ZERO).snow shouldBe (0.3 plusOrMinus 1e-9)
    vhs.pictureParams(0.0, Duration.ZERO).snow shouldBe 0.0
    TapePictureParams.of(Vhs()).snow shouldBe 0.0
  }

  @Test
  fun `snow that settles out is whole on the first frame and gone after`() {
    val vhs = Vhs(intensity = 0f, snow = 1f, settle = TapeSettle(1f, 1.seconds, Easing.Linear))

    vhs.isInert shouldBe false
    vhs.pictureParams(1.0, Duration.ZERO).snow shouldBe 1.0
    vhs.pictureParams(0.4, Duration.ZERO).snow shouldBe (0.4 plusOrMinus 1e-9)
    TapePictureParams.of(vhs).snow shouldBe 0.0
  }

  @Test
  fun `a row snows by the larger of the band's snow and the frame's`() {
    val params = TapePictureParams.of(Vhs(tracking = Tracking.Rolling(2.seconds, snow = 0.8f), snow = 0.3f))

    TapePictureSignal.snowWeight(0.0, params) shouldBe params.snow
    TapePictureSignal.snowWeight(0.25, params) shouldBe params.snow
    TapePictureSignal.snowWeight(0.5, params) shouldBe (0.4 plusOrMinus 1e-9)
    TapePictureSignal.snowWeight(1.0, params) shouldBe params.trackingSnow
  }

  @Test
  fun `the builder sets the snow`() {
    val effects = EffectsBuilder().vhs { snow = 0.5f }.build()

    effects shouldBe listOf(Vhs(snow = 0.5f))
  }
}

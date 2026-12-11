package dev.jordond.filmstrip.effects.filters.tape

import dev.jordond.filmstrip.edit.effectsOf
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.FULL_SHUTTER
import dev.jordond.filmstrip.effects.filters.betamax.BetaSpeed
import dev.jordond.filmstrip.effects.filters.betamax.Betamax
import dev.jordond.filmstrip.effects.filters.betamax.betamax
import dev.jordond.filmstrip.effects.filters.camcorder.Camcorder
import dev.jordond.filmstrip.effects.filters.hi8.Hi8
import dev.jordond.filmstrip.effects.filters.hi8.Hi8Speed
import dev.jordond.filmstrip.effects.filters.hi8.hi8
import dev.jordond.filmstrip.effects.filters.vhs.TapeClock
import dev.jordond.filmstrip.effects.filters.vhs.TapeSpeed
import dev.jordond.filmstrip.effects.filters.vhs.Tracking
import dev.jordond.filmstrip.effects.filters.vhs.Vhs
import dev.jordond.filmstrip.effects.filters.vhs.vhs
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class TapeFormatsTest {
  @Test
  fun `each format carries its own id`() {
    Betamax().id shouldBe EffectId("filmstrip.filters.betamax")
    Hi8().id shouldBe EffectId("filmstrip.filters.hi8")
  }

  @Test
  fun `each format sits beneath overlays and needs SDR`() {
    for (look in listOf<TapeLook>(Betamax(intensity = 0.5f), Hi8(intensity = 0.5f))) {
      withClue(look.id) {
        look.stage shouldBe EffectStage.Composite
        look.beneathOverlays shouldBe true
        look.requiresSdr shouldBe true
      }
    }
  }

  @Test
  fun `each format is inert at zero intensity and not at a half`() {
    Betamax(intensity = 0f).isInert shouldBe true
    Betamax(intensity = 0.5f).isInert shouldBe false
    Hi8(intensity = 0f).isInert shouldBe true
    Hi8(intensity = 0.5f).isInert shouldBe false
  }

  @Test
  fun `each format refuses an intensity out of range`() {
    shouldThrow<IllegalArgumentException> { Betamax(intensity = 1.5f) }
    shouldThrow<IllegalArgumentException> { Hi8(intensity = -0.1f) }
  }

  @Test
  fun `each format refuses a motion blur out of range and takes its ends`() {
    shouldThrow<IllegalArgumentException> { Vhs(motionBlur = 1.1f) }
    shouldThrow<IllegalArgumentException> { Betamax(motionBlur = -0.1f) }
    shouldThrow<IllegalArgumentException> { Hi8(motionBlur = 1.1f) }
    Vhs(motionBlur = 0f).motionShutter() shouldBe null
    Hi8(motionBlur = 1f).motionShutter() shouldBe FULL_SHUTTER
  }

  @Test
  fun `every block sets the motion blur`() {
    effectsOf { vhs { motionBlur(0.5f) } } shouldBe listOf(Vhs(motionBlur = 0.5f))
    effectsOf { betamax { motionBlur(0.5f) } } shouldBe listOf(Betamax(motionBlur = 0.5f))
    effectsOf { hi8 { motionBlur(0.5f) } } shouldBe listOf(Hi8(motionBlur = 0.5f))
  }

  @Test
  fun `each format redraws while held only on the wall clock`() {
    Betamax().redrawsWhileHeld shouldBe false
    Betamax(clock = TapeClock.Wall).redrawsWhileHeld shouldBe true
    Hi8(clock = TapeClock.Wall).redrawsWhileHeld shouldBe true
  }

  @Test
  fun `the defaults share a seed with a vhs`() {
    Betamax() shouldBe Betamax(1f, BetaSpeed.II, Vhs.DEFAULT_SEED, Tracking.Events(), TapeClock.Composition)
    Hi8() shouldBe Hi8(1f, Hi8Speed.SP, Vhs.DEFAULT_SEED, Tracking.Events(), TapeClock.Composition)
    TapeAudio().seed shouldBe Betamax().seed
  }

  @Test
  fun `an empty block builds the default look`() {
    effectsOf { betamax() } shouldBe listOf(Betamax())
    effectsOf { hi8() } shouldBe listOf(Hi8())
  }

  @Test
  fun `the betamax block sets every value`() {
    val built =
      effectsOf {
        betamax {
          intensity(0.6f)
          tape(BetaSpeed.III)
          seed(7)
          rolling { snow(0.8f) }
          clock(TapeClock.Wall)
        }
      }

    built shouldBe
      listOf(Betamax(0.6f, BetaSpeed.III, 7, Tracking.Rolling(snow = 0.8f), TapeClock.Wall))
  }

  @Test
  fun `the hi8 block sets every value`() {
    val built =
      effectsOf {
        hi8 {
          intensity(0.4f)
          tape(Hi8Speed.LP)
          seed(9)
          tracking(Tracking.Off)
          clock(TapeClock.Wall)
        }
      }

    built shouldBe listOf(Hi8(0.4f, Hi8Speed.LP, 9, Tracking.Off, TapeClock.Wall))
  }

  @Test
  fun `the vhs block sets every value`() {
    val settle = TapeSettle(0.5f, 2.seconds)
    val built =
      effectsOf {
        vhs {
          intensity(0.3f)
          tape(TapeSpeed.LP)
          seed(5)
          events(chance = 0.5f) {
            height(0.2f)
            shift(0.05f)
          }
          clock(TapeClock.Wall)
          settle(settle)
        }
      }

    built shouldBe
      listOf(
        Vhs(0.3f, TapeSpeed.LP, 5, Tracking.Events(0.5f, height = 0.2f, shift = 0.05f), TapeClock.Wall, settle),
      )
  }

  @Test
  fun `rolling sets the tracking`() {
    effectsOf { vhs { rolling(3.seconds) { snow(0.5f) } } } shouldBe
      listOf(Vhs(tracking = Tracking.Rolling(3.seconds, snow = 0.5f)))
  }

  @Test
  fun `a null settle clears one set before it`() {
    effectsOf {
      vhs {
        settle(from = 0.5f, over = 2.seconds)
        settle(null)
      }
    } shouldBe listOf(Vhs())
  }

  @Test
  fun `a camcorder inside a format is recorded ahead of the tape`() {
    effectsOf { betamax { camcorder { rec() } } }.map { it.id } shouldContainExactly
      listOf(Camcorder.ID, Betamax.ID)
    effectsOf { hi8 { camcorder { rec() } } }.map { it.id } shouldContainExactly
      listOf(Camcorder.ID, Hi8.ID)
  }

  @Test
  fun `a second camcorder inside one format fails by the format's name`() {
    val error =
      shouldThrow<IllegalArgumentException> {
        effectsOf {
          hi8 {
            camcorder { rec() }
            camcorder { rec() }
          }
        }
      }

    error.message shouldBe "A hi8 records one camcorder, and this hi8 already has one."
  }
}

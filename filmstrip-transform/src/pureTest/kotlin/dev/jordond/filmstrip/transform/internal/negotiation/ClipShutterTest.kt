package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.FULL_SHUTTER
import dev.jordond.filmstrip.effects.color.Sepia
import dev.jordond.filmstrip.effects.filters.betamax.Betamax
import dev.jordond.filmstrip.effects.filters.hi8.Hi8
import dev.jordond.filmstrip.effects.filters.tape.TapeSettle
import dev.jordond.filmstrip.effects.filters.vhs.Vhs
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class ClipShutterTest {
  private val fixture = PlannerFixture()

  @Test
  fun `every tape look opens the shutter wherever it is added`() {
    shutterOf(fixture.clip(effects = listOf(Vhs()))) shouldBe FULL_SHUTTER
    shutterOf(fixture.clip(), track = listOf(Betamax())) shouldBe FULL_SHUTTER
    shutterOf(fixture.clip(), composition = listOf(Hi8())) shouldBe FULL_SHUTTER
    shutterOf(fixture.clip(effects = listOf(Sepia(1f)))).shouldBeNull()
  }

  @Test
  fun `the shutter is the blur at the strength the look has`() {
    shutterOf(fixture.clip(effects = listOf(Vhs(intensity = 0.5f, motionBlur = 0.5f)))) shouldBe FULL_SHUTTER * 0.25
  }

  @Test
  fun `the longest shutter over a clip wins`() {
    shutterOf(
      fixture.clip(effects = listOf(Vhs(motionBlur = 0.25f))),
      composition = listOf(Hi8(motionBlur = 0.5f)),
    ) shouldBe FULL_SHUTTER * 0.5
  }

  @Test
  fun `a look that is inert or turned down to nothing leaves frames sharp`() {
    val settling = Vhs(intensity = 0f, settle = TapeSettle(1f, 1.seconds))

    shutterOf(fixture.clip(effects = listOf(Vhs(intensity = 0f)))).shouldBeNull()
    shutterOf(fixture.clip(effects = listOf(Vhs(motionBlur = 0f)))).shouldBeNull()
    shutterOf(fixture.clip(effects = listOf(settling))).shouldBeNull()
  }

  @Test
  fun `a settle does not change the shutter`() {
    val settling = Vhs(intensity = 0.5f, settle = TapeSettle(1f, 1.seconds))

    shutterOf(fixture.clip(effects = listOf(settling))) shouldBe FULL_SHUTTER * 0.5
  }

  @Test
  fun `a still and a colour stay sharp`() {
    val clips = listOf(fixture.clip(), fixture.imageClip(), fixture.solidClip())
    val composition = Composition(listOf(Track(clips)), effects = listOf(Vhs()))

    fixture
      .resolve(composition)
      .tracks
      .single()
      .clips
      .map { it.shutter } shouldBe listOf(FULL_SHUTTER, null, null)
  }

  private fun shutterOf(
    clip: Clip,
    track: List<EffectSpec> = emptyList(),
    composition: List<EffectSpec> = emptyList(),
  ): Duration? =
    fixture
      .resolve(Composition(listOf(Track(listOf(clip), effects = track)), effects = composition))
      .tracks
      .single()
      .clips
      .single()
      .shutter
}

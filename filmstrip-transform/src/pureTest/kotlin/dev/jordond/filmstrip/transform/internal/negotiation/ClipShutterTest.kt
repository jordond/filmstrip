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
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.resolve.NO_MOTION_BLUR
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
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

  @Test
  fun `a backend that cannot blur motion keeps the clip sharp and names each look`() {
    val composition =
      Composition(
        listOf(Track(listOf(fixture.clip(effects = listOf(Vhs()))), effects = listOf(Betamax(motionBlur = 0f)))),
        effects = listOf(Hi8()),
      )

    val export = sharpPlanner().negotiate(composition, askFor(composition, ExportSpec()))

    export.composition
      .shouldNotBeNull()
      .tracks
      .single()
      .clips
      .single()
      .shutter
      .shouldBeNull()
    val approximated =
      export.verdict
        .shouldBeInstanceOf<Verdict.Degraded>()
        .adjustments
        .filter { it.kind == AdjustmentKind.EffectApproximated }
    approximated.map { it.requested } shouldBe listOf(Vhs.ID.value, Hi8.ID.value)
    approximated.map { it.message }.distinct() shouldBe listOf(NO_MOTION_BLUR)
  }

  @Test
  fun `a backend that cannot blur motion says nothing when the blur is off`() {
    val composition = Composition(listOf(Track(listOf(fixture.clip(effects = listOf(Vhs(motionBlur = 0f)))))))

    sharpPlanner()
      .negotiate(
        composition,
        askFor(composition, ExportSpec()),
      ).verdict
      .shouldBeInstanceOf<Verdict.Capable>()
  }

  @Test
  fun `a strict export refuses a look its backend cannot blur`() {
    val composition = Composition(listOf(Track(listOf(fixture.clip(effects = listOf(Vhs()))))))

    sharpPlanner()
      .negotiate(composition, askFor(composition, ExportSpec(strict = true)))
      .verdict
      .shouldBeInstanceOf<Verdict.Incapable>()
  }

  private fun sharpPlanner() = fixture.planner(features = emptySet())

  private fun askFor(
    composition: Composition,
    spec: ExportSpec,
  ) = Ask(spec, fixture.device(), fixture.infos(composition), undecodable = emptyMap())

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

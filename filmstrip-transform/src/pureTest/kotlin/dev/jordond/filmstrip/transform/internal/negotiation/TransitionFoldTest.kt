package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.InertReason
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.composition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.resolve.effectsUnderFill
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class TransitionFoldTest {
  private val fixture = PlannerFixture()
  private val spec = ExportSpec().withFrameRate(FrameRate.ntsc(30))
  private val coral = ArgbColor(0xFFFF7F50.toInt())
  private val teal = ArgbColor(0xFF008080.toInt())
  private val dissolve = Transition(TransitionKind.Dissolve, 1.seconds)

  private fun video(): Clip = fixture.clip(duration = 6.seconds, audioRate = AUDIO_RATE)

  private fun solid(
    colour: ArgbColor = coral,
    length: Duration = 3.seconds,
  ): Clip = fixture.solidClip(colour, length)

  private fun resolve(edit: Composition): ResolvedComposition =
    fixture
      .planner()
      .negotiate(edit, Ask(spec, fixture.device(), fixture.infos(edit), undecodable = emptyMap()))
      .composition
      .shouldNotBeNull()

  private fun ResolvedComposition.primary(): List<ResolvedClip> = tracks.first().clips

  private fun ResolvedClip.colourIn(): ArgbColor =
    transitionIn
      .shouldNotBeNull()
      .partner
      .shouldBeInstanceOf<TransitionPartner.Colour>()
      .color

  private fun ResolvedClip.colourOut(): ArgbColor =
    transitionOut
      .shouldNotBeNull()
      .partner
      .shouldBeInstanceOf<TransitionPartner.Colour>()
      .color

  private fun ResolvedClip.range(): TimeRange = span

  private fun durationOf(edit: Composition): Duration =
    fixture
      .plan(edit, spec)
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.duration

  private fun ResolvedComposition.foldsAtJoin(): Boolean =
    primary().first().transitionOut?.partner is TransitionPartner.Colour

  @Test
  fun `a plain solid folds and its span shrinks by the window`() {
    val edit = composition(video(), solid().withTransitionIn(dissolve))

    val clips = resolve(edit).primary()

    clips.size shouldBe 2
    clips[0].colourOut() shouldBe coral
    clips[0].transitionOut?.window shouldBe TimeRange.of(5.seconds, 6.seconds)
    clips[1].range() shouldBe TimeRange.of(6.seconds, 8.seconds)
    clips[1].transitionIn.shouldBeNull()
    durationOf(edit) shouldBe 8.seconds
  }

  @Test
  fun `a folded solid keeps the source time of what is left`() {
    val clips = resolve(composition(video(), solid().withTransitionIn(dissolve))).primary()

    clips[1].start shouldBe 1.seconds
    clips[1].end shouldBe 3.seconds
    clips[1].sourceDuration shouldBe clips[1].outputDuration
  }

  @Test
  fun `a trailing solid the window consumes lays no pass`() {
    val edit = composition(video(), solid(length = 1.seconds).withTransitionIn(dissolve))

    val resolved = resolve(edit)

    resolved.primary().size shouldBe 1
    resolved.primary().single().colourOut() shouldBe coral
    resolved.primary().single().range() shouldBe TimeRange.of(Duration.ZERO, 6.seconds)
    durationOf(edit) shouldBe 6.seconds
  }

  @Test
  fun `a solid between two clips folds at both ends`() {
    val edit = composition(video(), solid().withTransitionIn(dissolve), video().withTransitionIn(dissolve))

    val clips = resolve(edit).primary()

    clips.size shouldBe 3
    clips[0].colourOut() shouldBe coral
    clips[1].range() shouldBe TimeRange.of(6.seconds, 7.seconds)
    clips[1].transitionIn.shouldBeNull()
    clips[1].transitionOut.shouldBeNull()
    clips[2].colourIn() shouldBe coral
    clips[2].range().start shouldBe 7.seconds
    clips[2].transitionIn?.window shouldBe TimeRange.of(7.seconds, 8.seconds)
    durationOf(edit) shouldBe 13.seconds
  }

  @Test
  fun `a solid folded away entirely between two clips lays no pass and keeps both colours`() {
    val edit =
      composition(video(), solid(length = 2.seconds).withTransitionIn(dissolve), video().withTransitionIn(dissolve))

    val clips = resolve(edit).primary()

    clips.size shouldBe 2
    clips[0].colourOut() shouldBe coral
    clips[1].colourIn() shouldBe coral
    clips[1].range().start shouldBe clips[0].range().endExclusive
  }

  @Test
  fun `two plain solids fold the outgoing one`() {
    val edit = composition(video(), solid(coral).withTransitionIn(dissolve), solid(teal).withTransitionIn(dissolve))

    val clips = resolve(edit).primary()

    clips.size shouldBe 3
    clips[0].colourOut() shouldBe coral
    clips[1].range() shouldBe TimeRange.of(6.seconds, 7.seconds)
    clips[1].transitionOut.shouldBeNull()
    clips[2].colourIn() shouldBe coral
    clips[2].range() shouldBe TimeRange.of(7.seconds, 10.seconds)
  }

  @Test
  fun `a plain solid folds into the clip after it too`() {
    val edit = composition(solid(), video().withTransitionIn(dissolve))

    val clips = resolve(edit).primary()

    clips[0].range() shouldBe TimeRange.of(Duration.ZERO, 2.seconds)
    clips[1].colourIn() shouldBe coral
    clips[1].range().start shouldBe 2.seconds
  }

  @Test
  fun `a fade through beside a solid is not folded`() {
    val fade = Transition(TransitionKind.FadeThrough(teal), 1.seconds)
    val clips = resolve(composition(video(), solid().withTransitionIn(fade))).primary()

    clips[1].range().start shouldBe 6.seconds
    clips[1].colourIn() shouldBe teal
    clips[0].colourOut() shouldBe teal
  }

  @Test
  fun `a solid under a live composition grade does not fold`() {
    val edit = composition(video(), solid().withTransitionIn(dissolve)).withEffects(listOf(Brightness(0.5f)))

    val clips = resolve(edit).primary()

    clips[0].transitionOut?.partner shouldBe TransitionPartner.Clip(1)
    clips[1].transitionIn?.partner shouldBe TransitionPartner.Clip(0)
    clips[1].range() shouldBe TimeRange.of(5.seconds, 8.seconds)
  }

  @Test
  fun `a solid with an effect of its own does not fold`() {
    val tinted = solid().withEffects(listOf(Brightness(0.5f))).withTransitionIn(dissolve)

    resolve(composition(video(), tinted)).primary()[0].transitionOut?.partner shouldBe TransitionPartner.Clip(1)
  }

  @Test
  fun `a solid on a track with an effect does not fold`() {
    val track = Track(listOf(video(), solid().withTransitionIn(dissolve)), effects = listOf(Brightness(0.5f)))
    val edit = Composition(listOf(track))

    resolve(edit).primary()[0].transitionOut?.partner shouldBe TransitionPartner.Clip(1)
  }

  @Test
  fun `a translucent solid does not fold`() {
    val glass = ArgbColor(0x80FF7F50.toInt())
    val edit = composition(video(), solid(glass).withTransitionIn(dissolve))

    resolve(edit).primary()[0].transitionOut?.partner shouldBe TransitionPartner.Clip(1)
  }

  @Test
  fun `a solid beside an inert composition effect still folds and the notice is listed`() {
    val edit = composition(video(), solid().withTransitionIn(dissolve)).withEffects(listOf(Brightness(1f)))

    val plan = fixture.plan(edit, spec).shouldBeInstanceOf<Verdict.Capable>().plan

    resolve(edit).primary()[0].colourOut() shouldBe coral
    plan.inertNotices.map { it.reason } shouldBe listOf(InertReason.NoChangeToFrame)
  }

  @Test
  fun `a plain solid as the last clip of a loop folds across the wrap`() {
    val edit =
      Composition(
        listOf(
          Track(listOf(video().withTransitionIn(dissolve), solid()), looping = true),
          Track(listOf(fixture.clip(duration = 20.seconds, audioRate = AUDIO_RATE)), content = TrackContent.Audio),
        ),
      )

    val clips = resolve(edit).primary()

    clips.map { it.sourceIndex } shouldBe listOf(0, 1, 0, 1, 0)
    clips[0].colourIn() shouldBe ArgbColor.Black
    clips.filter { it.sourceIndex == 1 }.forEach { solid ->
      solid.range().duration shouldBe 2.seconds
      solid.transitionOut.shouldBeNull()
    }
    listOf(2, 4).forEach { clips[it].colourIn() shouldBe coral }
    clips[1].range() shouldBe TimeRange.of(6.seconds, 8.seconds)
    clips[2].transitionIn?.window shouldBe TimeRange.of(8.seconds, 9.seconds)
  }

  @Test
  fun `a folded solid the composition end cuts inside the window still runs the whole window`() {
    val edit =
      Composition(
        listOf(
          Track(listOf(video().withTransitionIn(dissolve), solid(length = 4.seconds)), looping = true),
          Track(
            listOf(fixture.clip(duration = 9_500.milliseconds, audioRate = AUDIO_RATE)),
            content = TrackContent.Audio,
          ),
        ),
      )

    val clips = resolve(edit).primary()

    clips.map { it.sourceIndex } shouldBe listOf(0, 1, 0)
    clips[1].range() shouldBe TimeRange.of(6.seconds, 9.seconds)
    clips[2].transitionIn?.window shouldBe TimeRange.of(9.seconds, 10.seconds)
    clips[2].range().start shouldBe 9.seconds
  }

  @Test
  fun `the out ramp of a looping pass the end cuts starts with its window`() {
    val fade = Transition(TransitionKind.Dissolve, 1.seconds, audio = AudioCrossfade.EqualPower)
    val edit =
      Composition(
        listOf(
          Track(listOf(video().withTransitionIn(fade), video()), looping = true),
          Track(
            listOf(fixture.clip(duration = 11_500.milliseconds, audioRate = AUDIO_RATE)),
            content = TrackContent.Audio,
          ),
        ),
      )

    val clips = resolve(edit).primary()

    clips.map { it.sourceIndex } shouldBe listOf(0, 1, 0)
    val cut = clips[1]
    cut.range() shouldBe TimeRange.of(6.seconds, 11_500.milliseconds)
    cut.gain.gainAt(4_750.milliseconds) shouldBe 1f
    cut.gain.gainAt(5_250.milliseconds) shouldBeLessThan 1f
  }

  @Test
  fun `a translucent fill reaches a transition as its opaque colour`() {
    val glass = ArgbColor(0x80FF7F50.toInt())
    val edit = composition(video().withTransitionIn(dissolve)).withFill(Fill.Solid(glass))

    resolve(edit).primary().single().colourIn() shouldBe coral
  }

  @Test
  fun `a plain solid as the first clip of a loop folds from the second pass`() {
    val edit =
      Composition(
        listOf(
          Track(listOf(solid().withTransitionIn(dissolve), video()), looping = true),
          Track(listOf(fixture.clip(duration = 20.seconds, audioRate = AUDIO_RATE)), content = TrackContent.Audio),
        ),
      )

    val clips = resolve(edit).primary()

    clips[0].colourIn() shouldBe ArgbColor.Black
    clips[0].range().duration shouldBe 3.seconds
    clips[1].colourOut() shouldBe coral
    clips[2].transitionIn.shouldBeNull()
    clips[2].range().duration shouldBe 2.seconds
  }

  @Test
  fun `the solid folds exactly when no composition effect runs under the fill`() {
    val cases =
      listOf(
        emptyList(),
        listOf(Brightness(1f)),
        listOf(Brightness(0.5f)),
        listOf(Brightness(1f), Brightness(0.5f)),
      )

    cases.forEach { effects ->
      val edit = composition(video(), solid().withTransitionIn(dissolve)).withEffects(effects)
      val resolved = resolve(edit)

      resolved.foldsAtJoin() shouldBe resolved.effectsUnderFill.isEmpty()
    }
  }

  @Test
  fun `a composition geometry effect stops the fold`() {
    val edit = composition(video(), solid().withTransitionIn(dissolve)).withEffects(listOf(Rotate(180)))

    resolve(edit).primary()[0].transitionOut?.partner shouldBe TransitionPartner.Clip(1)
    resolve(edit).effectsUnderFill.shouldBeEmpty()
  }

  private companion object {
    const val AUDIO_RATE = 48_000
  }
}

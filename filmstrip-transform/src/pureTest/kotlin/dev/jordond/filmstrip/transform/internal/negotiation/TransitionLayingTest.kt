package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.clipOffsetsOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.edit.overlapsOf
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.composition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain.Companion.PRODUCT_TOLERANCE
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.resolve.crossfadeGainOf
import dev.jordond.filmstrip.transform.internal.resolve.curveOver
import dev.jordond.filmstrip.transform.internal.resolve.fadeEnvelope
import dev.jordond.filmstrip.transform.internal.resolve.laysLike
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class TransitionLayingTest {
  private val fixture = PlannerFixture()
  private val rate = FrameRate.ntsc(30)
  private val spec = ExportSpec().withFrameRate(rate)
  private val length = 6.seconds
  private val coral = ArgbColor(0xFFFF7F50.toInt())

  private fun clip(
    length: Duration = this.length,
    fadeOut: Duration = Duration.ZERO,
  ): Clip = fixture.clip(duration = length, audioRate = AUDIO_RATE, fadeOut = fadeOut)

  private fun dissolve(
    duration: Duration,
    audio: AudioCrossfade = AudioCrossfade.EqualPower,
    easing: Easing = Easing.Linear,
  ) = Transition(TransitionKind.Dissolve, duration, easing, audio)

  private fun fadeThrough(
    duration: Duration,
    audio: AudioCrossfade = AudioCrossfade.EqualPower,
  ) = Transition(TransitionKind.FadeThrough(coral), duration, audio = audio)

  private fun resolve(edit: Composition): ResolvedComposition =
    fixture
      .planner()
      .negotiate(edit, Ask(spec, fixture.device(), fixture.infos(edit), undecodable = emptyMap()))
      .composition
      .shouldNotBeNull()

  private fun durationOf(edit: Composition): Duration =
    fixture
      .plan(edit, spec)
      .shouldBeInstanceOf<Verdict.Capable>()
      .plan.duration

  private fun looped(
    clips: List<Clip>,
    runs: Duration,
  ): Composition =
    Composition(
      listOf(
        Track(clips, looping = true),
        Track(listOf(clip(runs)), content = TrackContent.Audio),
      ),
    )

  private fun ResolvedComposition.primary(): List<ResolvedClip> = tracks.first().clips

  private fun ResolvedClip.opens(): Duration = span.start

  private fun ResolvedClip.colour(edge: ResolvedTransition?): ArgbColor =
    edge
      .shouldNotBeNull()
      .partner
      .shouldBeInstanceOf<TransitionPartner.Colour>()
      .color

  @Test
  fun `spans and the plan duration follow the overlaps`() {
    val transitions = listOf(null, dissolve(1.seconds), dissolve(2.seconds))
    val edit = composition(clip(), clip().withTransitionIn(transitions[1]), clip().withTransitionIn(transitions[2]))
    val lengths = List(3) { length }
    val offsets = clipOffsetsOf(lengths, overlapsOf(transitions, looping = false))

    val clips = resolve(edit).primary()

    clips.map { it.opens() } shouldBe offsets
    clips.map { it.outputDuration } shouldBe lengths
    durationOf(edit) shouldBe offsets.last() + length
  }

  @Test
  fun `a fade through moves nothing`() {
    val edit = composition(clip(), clip().withTransitionIn(fadeThrough(2.seconds)), clip())
    val offsets = clipOffsetsOf(List(3) { length }, List(3) { Duration.ZERO })

    resolve(edit).primary().map { it.opens() } shouldBe offsets
    durationOf(edit) shouldBe offsets.last() + length
  }

  @Test
  fun `a fade through becomes a colour edge either side of the join`() {
    val clips = resolve(composition(clip(), clip().withTransitionIn(fadeThrough(2.seconds)))).primary()
    val join = clips[1].opens()
    val outgoing = checkNotNull(clips[0].transitionOut)
    val incoming = checkNotNull(clips[1].transitionIn)

    outgoing.window shouldBe TimeRange.of(join - 1.seconds, join)
    incoming.window shouldBe TimeRange.of(join, join + 1.seconds)
    outgoing.slots shouldBe outputSlotsOf(outgoing.window, rate)
    incoming.slots shouldBe outputSlotsOf(incoming.window, rate)
    outgoing.kind shouldBe TransitionKind.Dissolve
    incoming.kind shouldBe TransitionKind.Dissolve
    clips[0].colour(outgoing) shouldBe coral
    clips[1].colour(incoming) shouldBe coral
    clips[0].transitionIn.shouldBeNull()
    clips[1].transitionOut.shouldBeNull()
  }

  @Test
  fun `a dissolve between two clips partners each with the other`() {
    val clips = resolve(composition(clip(), clip().withTransitionIn(dissolve(1.seconds)))).primary()
    val window = TimeRange.of(clips[1].opens(), clips[0].span.endExclusive!!)

    checkNotNull(clips[0].transitionOut).window shouldBe window
    checkNotNull(clips[1].transitionIn).window shouldBe window
    checkNotNull(clips[0].transitionOut).partner shouldBe TransitionPartner.Clip(1)
    checkNotNull(clips[1].transitionIn).partner shouldBe TransitionPartner.Clip(0)
    checkNotNull(clips[1].transitionIn).slots shouldBe outputSlotsOf(window, rate)
  }

  @Test
  fun `a first clip gets a colour edge from the colour a gap shows`() {
    val dissolved = resolve(composition(clip().withTransitionIn(dissolve(1.seconds)))).primary().single()
    val white =
      resolve(
        Composition(listOf(Track(listOf(clip().withTransitionIn(dissolve(1.seconds))), start = 1.seconds)))
          .withFill(Fill.White),
      )
    val faded = resolve(composition(clip().withTransitionIn(fadeThrough(1.seconds)))).primary().single()

    dissolved.transitionIn?.window shouldBe TimeRange.of(Duration.ZERO, 1.seconds)
    dissolved.colour(dissolved.transitionIn) shouldBe ArgbColor.Black
    white.primary().single().let { it.colour(it.transitionIn) } shouldBe ArgbColor.White
    faded.transitionIn?.window shouldBe TimeRange.of(Duration.ZERO, 500.milliseconds)
    faded.colour(faded.transitionIn) shouldBe coral
  }

  @Test
  fun `a last clip transition out is a colour edge over its final tail`() {
    val plain = composition(clip(), clip())
    val dissolved = composition(clip(), clip().withTransitionOut(dissolve(1.seconds)))
    val faded = composition(clip(), clip().withTransitionOut(fadeThrough(1.seconds)))

    val last = resolve(dissolved).primary().last()
    val end = checkNotNull(last.span.endExclusive)
    val edge = checkNotNull(last.transitionOut)

    edge.window shouldBe TimeRange.of(end - 1.seconds, end)
    edge.slots shouldBe outputSlotsOf(edge.window, rate)
    last.colour(edge) shouldBe ArgbColor.Black
    transitionProgressAt(edge.slots.last, edge.slots, edge.easing) shouldBe 1.0
    last.span shouldBe resolve(plain).primary().last().span
    durationOf(dissolved) shouldBe durationOf(plain)

    val fade = resolve(faded).primary().last()
    checkNotNull(fade.transitionOut).window shouldBe TimeRange.of(end - 500.milliseconds, end)
    fade.colour(fade.transitionOut) shouldBe coral
  }

  @Test
  fun `a transition out gain half way through the tail is the ramp times the clip level`() {
    val level = 0.5f
    val edit = composition(clip(), clip().withAudio(AudioLevel.Volume(level)).withTransitionOut(dissolve(1.seconds)))
    val last = resolve(edit).primary().last()
    val middle = length - 500.milliseconds

    last.gain.gainAt(middle) shouldBe
      (crossfadeGainOf(AudioCrossfade.EqualPower, 1.seconds, rising = false).gainAt(500.milliseconds) * level)
        .plusOrMinus(PRODUCT_TOLERANCE)
    last.gain.gainAt(length - 1.seconds - 1.nanoseconds) shouldBe level
  }

  @Test
  fun `a cut transition out keeps the level until the middle of the tail and drops to zero at it`() {
    val level = 0.5f
    val edit =
      composition(
        clip(),
        clip().withAudio(AudioLevel.Volume(level)).withTransitionOut(dissolve(1.seconds, AudioCrossfade.Cut)),
      )
    val gain = resolve(edit).primary().last().gain
    val middle = length - 500.milliseconds

    gain.gainAt(middle - 1.nanoseconds) shouldBe level
    gain.gainAt(middle) shouldBe 0f
    gain.gainAt(length) shouldBe 0f
  }

  @Test
  fun `a fade through cut leaves the gains flat`() {
    val edit = composition(clip(), clip().withTransitionIn(fadeThrough(1.seconds, AudioCrossfade.Cut)))
    val clips = resolve(edit).primary()

    clips[0].gain.gainAt(length - 1.nanoseconds) shouldBe 1f
    clips[1].gain.gainAt(Duration.ZERO) shouldBe 1f
  }

  @Test
  fun `a single clip with both fields carries both edges`() {
    val clip = clip().withTransitionIn(dissolve(1.seconds)).withTransitionOut(fadeThrough(2.seconds))

    val laid = resolve(composition(clip)).primary().single()

    laid.transitionIn?.window shouldBe TimeRange.of(Duration.ZERO, 1.seconds)
    laid.transitionOut?.window shouldBe TimeRange.of(length - 1.seconds, length)
    laid.colour(laid.transitionIn) shouldBe ArgbColor.Black
    laid.colour(laid.transitionOut) shouldBe coral
  }

  @Test
  fun `gain half way through an outgoing window is the ramp times the clip level`() {
    val level = 0.5f
    val edit = composition(clip().withAudio(AudioLevel.Volume(level)), clip().withTransitionIn(dissolve(1.seconds)))
    val clips = resolve(edit).primary()

    val outgoing = crossfadeGainOf(AudioCrossfade.EqualPower, 1.seconds, rising = false)
    val incoming = crossfadeGainOf(AudioCrossfade.EqualPower, 1.seconds, rising = true)

    clips[0].gain.gainAt(length - 500.milliseconds) shouldBe
      (outgoing.gainAt(500.milliseconds) * level).plusOrMinus(PRODUCT_TOLERANCE)
    clips[1].gain.gainAt(500.milliseconds) shouldBe incoming.gainAt(500.milliseconds).plusOrMinus(PRODUCT_TOLERANCE)
  }

  @Test
  fun `a clip fade crossing the window stays within twice the tolerance`() {
    val level = 0.5f
    val fade = 2.seconds
    val first = clip(fadeOut = fade).withAudio(AudioLevel.Volume(level))
    val clips = resolve(composition(first, clip().withTransitionIn(dissolve(1.seconds)))).primary()
    val ramp = crossfadeGainOf(AudioCrossfade.EqualPower, 1.seconds, rising = false)
    val envelope = fadeEnvelope(Duration.ZERO, fade).curveOver(length)

    listOf(100, 350, 500, 650, 900).forEach { millis ->
      val inWindow = millis.milliseconds
      val at = length - 1.seconds + inWindow
      clips[0].gain.gainAt(at) shouldBe
        (ramp.gainAt(inWindow) * envelope.gainAt(at) * level).plusOrMinus(2 * PRODUCT_TOLERANCE)
    }
  }

  @Test
  fun `a looping first clip has a colour partner then a clip partner`() {
    val clips =
      looped(
        listOf(clip().withTransitionIn(dissolve(1.seconds)), clip()),
        20.seconds,
      ).let(::resolve).primary()

    clips.map { it.sourceIndex } shouldBe listOf(0, 1, 0, 1)
    checkNotNull(clips[0].transitionIn).partner.shouldBeInstanceOf<TransitionPartner.Colour>()
    checkNotNull(clips[2].transitionIn).partner shouldBe TransitionPartner.Clip(1)
    checkNotNull(clips[1].transitionOut).partner shouldBe TransitionPartner.Clip(2)
    checkNotNull(clips[1].transitionOut).window shouldBe checkNotNull(clips[2].transitionIn).window
    clips[3].transitionOut.shouldBeNull()
  }

  @Test
  fun `a looping fade through wrap is a colour edge on every pass but the last laid`() {
    val clips =
      looped(
        listOf(clip().withTransitionIn(fadeThrough(1.seconds)), clip()),
        20.seconds,
      ).let(::resolve).primary()

    clips.map { it.sourceIndex } shouldBe listOf(0, 1, 0, 1)
    listOf(0, 2).forEach { clips[it].colour(clips[it].transitionIn) shouldBe coral }
    clips[0].transitionOut.shouldBeNull()
    clips[1].colour(clips[1].transitionOut) shouldBe coral
    clips[2].transitionOut.shouldBeNull()
    clips[3].transitionOut.shouldBeNull()
    clips[3].transitionIn.shouldBeNull()
  }

  @Test
  fun `a looping pass cut inside a window keeps the full window and slots`() {
    val clips =
      looped(listOf(clip().withTransitionIn(dissolve(1.seconds)), clip()), 11_500.milliseconds)
        .let(::resolve)
        .primary()
    val cut = clips.last()
    val window = TimeRange.of(cut.opens(), cut.opens() + 1.seconds)

    cut.span.endExclusive shouldBe 11_500.milliseconds
    checkNotNull(cut.transitionIn).window shouldBe window
    checkNotNull(cut.transitionIn).slots shouldBe outputSlotsOf(window, rate)
    cut.transitionOut.shouldBeNull()
    checkNotNull(clips[clips.lastIndex - 1].transitionOut).slots shouldBe outputSlotsOf(window, rate)
  }

  @Test
  fun `a looping track lays by the period and the offsets`() {
    val transitions = listOf(dissolve(1.seconds), null)
    val clips = looped(listOf(clip().withTransitionIn(transitions[0]), clip()), 20.seconds).let(::resolve).primary()
    val offsets = clipOffsetsOf(List(2) { length }, overlapsOf(transitions, looping = true))
    val period = length * 2 - 1.seconds

    clips.map { it.opens() } shouldBe listOf(offsets[0], offsets[1], offsets[0] + period, offsets[1] + period)
  }

  @Test
  fun `laysLike is false for a moved span`() {
    val short = resolve(composition(clip(), clip().withTransitionIn(dissolve(1.seconds))))
    val long = resolve(composition(clip(), clip().withTransitionIn(dissolve(2.seconds))))

    short.laysLike(long) shouldBe false
  }

  @Test
  fun `laysLike is false for a changed partner`() {
    val edit = composition(clip().withTransitionIn(dissolve(1.seconds)))

    resolve(edit).laysLike(resolve(edit.withFill(Fill.White))) shouldBe false
  }

  @Test
  fun `laysLike is false when a fold flips`() {
    val edit = composition(clip(), fixture.solidClip(coral, 3.seconds).withTransitionIn(dissolve(1.seconds)))

    resolve(edit).laysLike(resolve(edit.withEffects(listOf(Brightness(0.5f))))) shouldBe false
  }

  @Test
  fun `laysLike is true for a changed effect parameter`() {
    val edit = composition(clip().withEffects(listOf(Brightness(0.5f))), clip().withTransitionIn(dissolve(1.seconds)))
    val other = composition(clip().withEffects(listOf(Brightness(0.6f))), clip().withTransitionIn(dissolve(1.seconds)))

    resolve(edit).laysLike(resolve(other)) shouldBe true
  }

  @Test
  fun `a progress at the last slot of an edge shows the later side alone`() {
    val edge =
      checkNotNull(resolve(composition(clip(), clip().withTransitionIn(dissolve(1.seconds)))).primary()[1].transitionIn)

    transitionProgressAt(edge.slots.last, edge.slots, edge.easing) shouldBe 1.0
    transitionProgressAt(edge.slots.first - 1, edge.slots, edge.easing) shouldBe 0.0
  }

  @Test
  fun `the lane flips on each overlap`() {
    val edit =
      composition(
        clip(),
        clip().withTransitionIn(dissolve(1.seconds)),
        clip().withTransitionIn(dissolve(1.seconds)),
        clip().withTransitionIn(dissolve(1.seconds)),
      )

    resolve(edit).primary().map { it.lane } shouldBe listOf(0, 1, 0, 1)
  }

  @Test
  fun `the lane stays put across a cut and a colour edge`() {
    val cut = composition(clip(), clip(), clip().withTransitionIn(dissolve(1.seconds)), clip())
    val faded =
      composition(clip(), clip().withTransitionIn(dissolve(1.seconds)), clip().withTransitionIn(fadeThrough(2.seconds)))
    val folded =
      composition(
        clip(),
        clip().withTransitionIn(dissolve(1.seconds)),
        fixture.solidClip(coral, 3.seconds).withTransitionIn(dissolve(1.seconds)),
        clip(),
      )
    val opening =
      composition(clip().withTransitionIn(dissolve(1.seconds)), clip().withTransitionIn(dissolve(1.seconds)))

    resolve(cut).primary().map { it.lane } shouldBe listOf(0, 0, 1, 1)
    resolve(faded).primary().map { it.lane } shouldBe listOf(0, 1, 1)
    resolve(folded).primary().map { it.lane } shouldBe listOf(0, 1, 1, 1)
    resolve(opening).primary().map { it.lane } shouldBe listOf(0, 1)
  }

  @Test
  fun `a looping single clip alternates its lane per pass`() {
    val clips = looped(listOf(clip().withTransitionIn(dissolve(1.seconds))), 20.seconds).let(::resolve).primary()

    clips.size shouldBe 4
    clips.map { it.lane } shouldBe listOf(0, 1, 0, 1)
  }

  @Test
  fun `a looping fade through wrap keeps the lane across the wrap`() {
    val clips =
      looped(listOf(clip().withTransitionIn(fadeThrough(1.seconds)), clip()), 20.seconds).let(::resolve).primary()

    clips.map { it.lane } shouldBe listOf(0, 0, 0, 0)
  }

  @Test
  fun `a run starts where an overlapped clip starts`() {
    val clips = resolve(composition(clip(), clip().withTransitionIn(dissolve(1.seconds)))).primary()

    clips[1].runStart shouldBe clips[1].start
  }

  @Test
  fun `a last clip transition out keeps the lane its transition in chose`() {
    val edit =
      composition(
        clip(),
        clip().withTransitionIn(dissolve(1.seconds)),
        clip().withTransitionIn(dissolve(1.seconds)).withTransitionOut(dissolve(1.seconds)),
      )

    val last = resolve(edit).primary().last()

    last.lane shouldBe 0
    last.transitionOut.shouldNotBeNull()
  }

  private companion object {
    const val AUDIO_RATE = 48_000
  }
}

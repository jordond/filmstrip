package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.transitionLeadOf
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.composition
import dev.jordond.filmstrip.transform.internal.shouldBeRefusedFor
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class TransitionRefusalTest {
  private val fixture = PlannerFixture()
  private val length = 6.seconds

  private fun clip(length: Duration = this.length): Clip = fixture.clip(duration = length, audioRate = AUDIO_RATE)

  private fun dissolve(duration: Duration) = Transition(TransitionKind.Dissolve, duration)

  private fun fadeThrough(duration: Duration) = Transition(TransitionKind.FadeThrough(), duration)

  private fun looped(vararg clips: Clip): Composition =
    Composition(
      listOf(
        Track(clips.toList(), looping = true),
        Track(listOf(clip()), content = TrackContent.Audio),
      ),
    )

  private fun Composition.refusal() =
    fixture
      .plan(this)
      .shouldBeInstanceOf<Verdict.Incapable>()
      .reasons
      .single()

  private fun Composition.plans() = fixture.plan(this).shouldBeInstanceOf<Verdict.Capable>()

  @Test
  fun `a lead and a tail one nanosecond over the clip are refused with track and clip`() {
    val tail = dissolve(2.seconds)
    val lead = dissolve(length - tail.duration + 1.nanoseconds)
    val edit = composition(clip(), clip().withTransitionIn(lead), clip().withTransitionIn(tail))

    edit.refusal().shouldBeRefusedFor(CompositionProblem.TransitionsOverlap, 0, 1)
  }

  @Test
  fun `a lead and a tail that sum to exactly the clip plan`() {
    val tail = dissolve(2.seconds)
    val lead = dissolve(length - tail.duration)
    composition(clip(), clip().withTransitionIn(lead), clip().withTransitionIn(tail)).plans()
  }

  @Test
  fun `a lead from the middle of the range plans and one past it is refused`() {
    val tail = dissolve(2.seconds)
    composition(clip(), clip().withTransitionIn(dissolve(3.seconds)), clip().withTransitionIn(tail)).plans()
    composition(clip(), clip().withTransitionIn(dissolve(5.seconds)), clip().withTransitionIn(tail))
      .refusal()
      .shouldBeRefusedFor(CompositionProblem.TransitionsOverlap, 0, 1)
  }

  @Test
  fun `a transition longer than its first clip is refused`() {
    val edit = composition(clip().withTransitionIn(dissolve(length + 1.nanoseconds)))

    edit.refusal().shouldBeRefusedFor(CompositionProblem.TransitionsOverlap, 0, 0)
  }

  @Test
  fun `the last clip of a looping track is refused on the lead of the first`() {
    val first = clip().withTransitionIn(dissolve(3.seconds))
    val last = clip(4.seconds).withTransitionIn(dissolve(2.seconds))

    looped(first, last).refusal().shouldBeRefusedFor(CompositionProblem.TransitionsOverlap, 0, 1)
  }

  @Test
  fun `a looping last clip passes when its lead and the first lead fit`() {
    val first = clip().withTransitionIn(dissolve(2.seconds))
    val last = clip(4.seconds).withTransitionIn(dissolve(2.seconds))

    looped(first, last).plans()
  }

  @Test
  fun `the same clips pass on a track that does not loop`() {
    val first = clip().withTransitionIn(dissolve(3.seconds))
    val last = clip(4.seconds).withTransitionIn(dissolve(2.seconds))

    composition(first, last).plans()
  }

  @Test
  fun `a single looping clip needs twice the lead to fit`() {
    val transition = dissolve(length / 2)
    looped(clip().withTransitionIn(transition)).plans()
    looped(clip().withTransitionIn(dissolve(length / 2 + 1.nanoseconds)))
      .refusal()
      .shouldBeRefusedFor(CompositionProblem.TransitionsOverlap, 0, 0)
  }

  @Test
  fun `a single clip that does not loop takes a lead longer than half`() {
    composition(clip().withTransitionIn(dissolve(length - 1.seconds))).plans()
  }

  @Test
  fun `a transition out on the last clip of a track that does not loop plans`() {
    composition(clip(), clip().withTransitionOut(dissolve(2.seconds))).plans()
  }

  @Test
  fun `a transition out on the first of two clips is refused whatever the second does`() {
    val out = dissolve(1.seconds)

    composition(clip().withTransitionOut(out), clip())
      .refusal()
      .shouldBeRefusedFor(CompositionProblem.TransitionOutNotLast, 0, 0)
    composition(clip().withTransitionOut(out), clip().withTransitionIn(dissolve(1.seconds)))
      .refusal()
      .shouldBeRefusedFor(CompositionProblem.TransitionOutNotLast, 0, 0)
  }

  @Test
  fun `a transition out on a looping track is refused on the last clip and on a single clip`() {
    val out = dissolve(1.seconds)

    looped(clip(), clip().withTransitionOut(out))
      .refusal()
      .shouldBeRefusedFor(CompositionProblem.TransitionOutNotLast, 0, 1)
    looped(clip().withTransitionOut(out))
      .refusal()
      .shouldBeRefusedFor(CompositionProblem.TransitionOutNotLast, 0, 0)
  }

  @Test
  fun `a single clip with a transition out plans once its track stops looping`() {
    val single = clip().withTransitionOut(dissolve(1.seconds))

    looped(single).refusal().shouldBeRefusedFor(CompositionProblem.TransitionOutNotLast, 0, 0)
    composition(single).plans()
  }

  @Test
  fun `a last clip with a lead and a transition out one nanosecond over is refused`() {
    val lead = dissolve(4.seconds)
    val over = dissolve(length - lead.duration + 1.nanoseconds)

    composition(clip(), clip().withTransitionIn(lead).withTransitionOut(over))
      .refusal()
      .shouldBeRefusedFor(CompositionProblem.TransitionsOverlap, 0, 1)
  }

  @Test
  fun `a last clip with a lead and a transition out that sum to the clip plans`() {
    val lead = dissolve(4.seconds)

    composition(clip(), clip().withTransitionIn(lead).withTransitionOut(dissolve(length - lead.duration))).plans()
  }

  @Test
  fun `a fade through out counts half its duration`() {
    val lead = dissolve(4.seconds)
    val out = fadeThrough(4.seconds)
    transitionLeadOf(out) shouldBeLessThanOrEqualTo (length - lead.duration)

    composition(clip(), clip().withTransitionIn(lead).withTransitionOut(out)).plans()
    composition(clip(), clip().withTransitionIn(lead).withTransitionOut(fadeThrough(4.seconds + 2.nanoseconds)))
      .refusal()
      .shouldBeRefusedFor(CompositionProblem.TransitionsOverlap, 0, 1)
  }

  @Test
  fun `a wipe a slide and a push out plan on a last clip and count their whole duration`() {
    val lead = dissolve(3.seconds)
    TransitionEdge.entries.forEach { edge ->
      listOf(TransitionKind.Wipe(edge), TransitionKind.Slide(edge), TransitionKind.Push(edge)).forEach { kind ->
        val out = Transition(kind, length - lead.duration)
        val over = out.withDuration(out.duration + 1.nanoseconds)
        transitionLeadOf(out) shouldBe out.duration

        composition(clip(), clip().withTransitionIn(lead).withTransitionOut(out)).plans()
        composition(clip(), clip().withTransitionIn(lead).withTransitionOut(over))
          .refusal()
          .shouldBeRefusedFor(CompositionProblem.TransitionsOverlap, 0, 1)
      }
    }
  }

  @Test
  fun `a transition out that is not last is refused before an overlap`() {
    val tooLong = dissolve(length + 1.nanoseconds)

    composition(clip().withTransitionIn(tooLong).withTransitionOut(tooLong), clip())
      .refusal()
      .shouldBeRefusedFor(CompositionProblem.TransitionOutNotLast, 0, 0)
  }

  @Test
  fun `one clip with a first clip transition reports a transition as a copy blocker`() {
    val edit = composition(clip().withTransitionIn(fadeThrough(1.seconds)))

    edit.plans().plan.copyBlockedBy shouldContain CopyBlocker.ClipHasTransition
  }

  @Test
  fun `one clip with only a transition out reports a transition as a copy blocker`() {
    val edit = composition(clip().withTransitionOut(fadeThrough(1.seconds)))

    edit.plans().plan.copyBlockedBy shouldContain CopyBlocker.ClipHasTransition
  }

  private companion object {
    const val AUDIO_RATE = 48_000
  }
}

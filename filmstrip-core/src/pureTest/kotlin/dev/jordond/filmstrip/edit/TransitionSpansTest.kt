package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class TransitionSpansTest {
  private val dissolve = Transition(TransitionKind.Dissolve, 1.seconds)
  private val shortDissolve = Transition(TransitionKind.Dissolve, 500.milliseconds)
  private val fade = Transition(TransitionKind.FadeThrough(), 1.seconds)
  private val lengths = listOf(4.seconds, 6.seconds, 5.seconds)

  @Test
  fun aDissolveLeadsOverItsWholeDuration() {
    transitionLeadOf(dissolve) shouldBe 1.seconds
  }

  @Test
  fun aFadeThroughLeadsOverHalfItsDuration() {
    transitionLeadOf(fade) shouldBe 500.milliseconds
  }

  @Test
  fun noTransitionLeadsOverNothing() {
    transitionLeadOf(null) shouldBe Duration.ZERO
  }

  @Test
  fun theOverlapsOfATrackThatDoesNotLoopZeroTheFirstClip() {
    overlapsOf(listOf(dissolve, dissolve, shortDissolve), looping = false) shouldBe
      listOf(Duration.ZERO, 1.seconds, 500.milliseconds)
  }

  @Test
  fun theOverlapsOfALoopingTrackKeepTheFirstClip() {
    overlapsOf(listOf(dissolve, null, shortDissolve), looping = true) shouldBe
      listOf(1.seconds, Duration.ZERO, 500.milliseconds)
  }

  @Test
  fun aFadeThroughMovesNoClip() {
    overlapsOf(listOf(null, fade, fade), looping = true) shouldBe List(3) { Duration.ZERO }
  }

  @Test
  fun clipsOpenWhereTheOneBeforeEndsLessTheirOverlap() {
    clipOffsetsOf(lengths, listOf(Duration.ZERO, 1.seconds, 500.milliseconds)) shouldBe
      listOf(Duration.ZERO, 3.seconds, 8_500.milliseconds)
  }

  @Test
  fun clipsWithNoOverlapOpenEndToEnd() {
    clipOffsetsOf(lengths, List(3) { Duration.ZERO }) shouldBe listOf(Duration.ZERO, 4.seconds, 10.seconds)
  }

  @Test
  fun aLengthWithoutAnOverlapIsRefused() {
    assertFailsWith<IllegalArgumentException> { clipOffsetsOf(lengths, listOf(Duration.ZERO)) }
  }
}

package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.motion.Easing
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class, InternalFilmstripApi::class)
class TransitionTest {
  private val fade =
    Transition(TransitionKind.FadeThrough(ArgbColor.White), 1.seconds, Easing.EaseIn, AudioCrossfade.Linear)

  @Test
  fun aDurationOfZeroOrLessIsRefused() {
    assertFailsWith<IllegalArgumentException> { Transition(TransitionKind.Dissolve, Duration.ZERO) }
    assertFailsWith<IllegalArgumentException> { Transition(TransitionKind.Dissolve, (-1).seconds) }
  }

  @Test
  fun anInfiniteDurationIsRefused() {
    assertFailsWith<IllegalArgumentException> { Transition(TransitionKind.Dissolve, Duration.INFINITE) }
  }

  @Test
  fun aTranslucentFadeThroughColourIsRefused() {
    assertFailsWith<IllegalArgumentException> { TransitionKind.FadeThrough(ArgbColor(0x80FF0000)) }
    assertFailsWith<IllegalArgumentException> { TransitionKind.FadeThrough(ArgbColor.Transparent) }
  }

  @Test
  fun aFadeThroughDefaultsToBlack() {
    TransitionKind.FadeThrough().color shouldBe ArgbColor.Black
  }

  @Test
  fun aDissolveOverlapsByItsWholeDuration() {
    Transition(TransitionKind.Dissolve, 800.milliseconds).overlap shouldBe 800.milliseconds
  }

  @Test
  fun aFadeThroughOverlapsNothing() {
    fade.overlap shouldBe Duration.ZERO
  }

  @Test
  fun theDefaultsAreLinearAndEqualPower() {
    val transition = Transition(TransitionKind.Dissolve, 1.seconds)

    transition.easing shouldBe Easing.Linear
    transition.audio shouldBe AudioCrossfade.EqualPower
  }

  @Test
  fun eachWitherChangesOnlyItsOwnField() {
    fade.withKind(TransitionKind.Dissolve) shouldBe
      Transition(TransitionKind.Dissolve, 1.seconds, Easing.EaseIn, AudioCrossfade.Linear)
    fade.withDuration(2.seconds) shouldBe
      Transition(TransitionKind.FadeThrough(ArgbColor.White), 2.seconds, Easing.EaseIn, AudioCrossfade.Linear)
    fade.withEasing(Easing.EaseOut) shouldBe
      Transition(TransitionKind.FadeThrough(ArgbColor.White), 1.seconds, Easing.EaseOut, AudioCrossfade.Linear)
    fade.withAudio(AudioCrossfade.Cut) shouldBe
      Transition(TransitionKind.FadeThrough(ArgbColor.White), 1.seconds, Easing.EaseIn, AudioCrossfade.Cut)
  }

  @Test
  fun withDurationRefusesZero() {
    assertFailsWith<IllegalArgumentException> { fade.withDuration(Duration.ZERO) }
  }

  @Test
  fun aFadeThroughWithersItsColour() {
    TransitionKind.FadeThrough().withColor(ArgbColor.White) shouldBe TransitionKind.FadeThrough(ArgbColor.White)
    assertFailsWith<IllegalArgumentException> { TransitionKind.FadeThrough().withColor(ArgbColor.Transparent) }
  }

  @Test
  fun aWipeASlideAndAPushOverlapByTheirWholeDuration() {
    TransitionEdge.entries.forEach { edge ->
      listOf(TransitionKind.Wipe(edge), TransitionKind.Slide(edge), TransitionKind.Push(edge)).forEach { kind ->
        Transition(kind, 800.milliseconds).overlap shouldBe 800.milliseconds
      }
    }
  }

  @Test
  fun aWipeASlideAndAPushLeadAndTrailByTheirWholeDuration() {
    listOf(
      TransitionKind.Wipe(TransitionEdge.Top),
      TransitionKind.Slide(TransitionEdge.End),
      TransitionKind.Push(TransitionEdge.Bottom),
    ).forEach { kind ->
      transitionLeadOf(Transition(kind, 1.5.seconds)) shouldBe 1.5.seconds
    }
  }

  @Test
  fun withFromChangesTheEdgeOfEachEdgedKind() {
    TransitionKind.Wipe(TransitionEdge.Start).withFrom(TransitionEdge.Top) shouldBe
      TransitionKind.Wipe(TransitionEdge.Top)
    TransitionKind.Slide(TransitionEdge.Start).withFrom(TransitionEdge.End) shouldBe
      TransitionKind.Slide(TransitionEdge.End)
    TransitionKind.Push(TransitionEdge.Start).withFrom(TransitionEdge.Bottom) shouldBe
      TransitionKind.Push(TransitionEdge.Bottom)
  }

  @Test
  fun kindsOfTheSameEdgeDifferByKind() {
    TransitionKind.Wipe(TransitionEdge.Start) shouldNotBe TransitionKind.Slide(TransitionEdge.Start)
    TransitionKind.Slide(TransitionEdge.Start) shouldNotBe TransitionKind.Push(TransitionEdge.Start)
  }

  @Test
  fun aListOfMixedKindsInfersTheKind() {
    val kinds = listOf(TransitionKind.Wipe(TransitionEdge.Start), TransitionKind.Dissolve)
    val first: TransitionKind = kinds.first()

    first shouldBe TransitionKind.Wipe(TransitionEdge.Start)
  }
}

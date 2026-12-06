package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class TrackTransitionDurationTest {
  private val dissolve = Transition(TransitionKind.Dissolve, 800.milliseconds)
  private val fade = Transition(TransitionKind.FadeThrough(ArgbColor.White), 1.seconds)

  @Test
  fun aMiddleDissolveOfThreeClipsShortensTheTrackAndMovesTheLaterClips() {
    val lengths = listOf(4.seconds, 5.seconds, 6.seconds)
    val track = Track(listOf(clip(4), clip(5, transitionIn = dissolve), clip(6)), start = 2.seconds)
    val offsets = clipOffsetsOf(lengths, overlapsOf(listOf(null, dissolve, null), looping = false))

    track.clipSpans shouldBe
      lengths.indices.map { TimeRange(2.seconds + offsets[it], 2.seconds + offsets[it] + lengths[it]) }
    track.duration shouldBe 2.seconds + lengths.fold(Duration.ZERO) { sum, length -> sum + length } - dissolve.overlap
  }

  @Test
  fun aFadeThroughMovesNothing() {
    val plain = Track(listOf(clip(4), clip(5), clip(6)))
    val faded = Track(listOf(clip(4), clip(5, transitionIn = fade), clip(6, transitionIn = fade)))

    faded.duration shouldBe plain.duration
    faded.clipSpans shouldBe plain.clipSpans
  }

  @Test
  fun aDissolveIntoTheFirstClipMovesNothingOnATrackThatPlaysOnce() {
    val plain = Track(listOf(clip(4), clip(5)))
    val track = Track(listOf(clip(4, transitionIn = dissolve), clip(5)))

    track.duration shouldBe plain.duration
    track.clipSpans shouldBe plain.clipSpans
  }

  @Test
  fun aTransitionOutOnTheLastClipChangesNoDuration() {
    listOf(dissolve, fade).forEach { out ->
      val plain = Track(listOf(clip(4), clip(5, transitionIn = dissolve)))
      val track = Track(listOf(clip(4), clip(5, transitionIn = dissolve, transitionOut = out)))

      track.duration shouldBe plain.duration
      track.clipSpans shouldBe plain.clipSpans
      Composition(listOf(track)).duration shouldBe Composition(listOf(plain)).duration
    }
  }

  @Test
  fun anUnprobedClipLeavesTheSpansNull() {
    val open = Clip(MediaSource.ofPath("/fixtures/open.mp4"))
    val track = Track(listOf(clip(4), open))

    track.clipSpans shouldBe null
    track.duration shouldBe null
  }

  @Test
  fun anEmptyTrackRunsToItsStart() {
    Track(emptyList(), start = 3.seconds).duration shouldBe 3.seconds
    Track(emptyList()).clipSpans shouldBe emptyList()
  }

  @Test
  fun theBuilderSetsEachTransition() {
    val source = MediaSource.ofPath("/fixtures/a.mp4")
    val clip =
      clipOf(source) {
        transitionIn(TransitionKind.Dissolve, 800.milliseconds)
        transitionOut(fade)
      }

    clip.transitionIn shouldBe dissolve
    clip.transitionOut shouldBe fade
    clipOf(source) { transitionOut(TransitionKind.Dissolve, 800.milliseconds) }.transitionOut shouldBe dissolve
    clipOf(source) { transitionIn(fade) }.transitionIn shouldBe fade
  }

  private fun clip(
    seconds: Int,
    transitionIn: Transition? = null,
    transitionOut: Transition? = null,
  ): Clip =
    Clip(
      source = MediaSource.ofPath("/fixtures/clip$seconds.mp4"),
      trim = TimeRange(Duration.ZERO, seconds.seconds),
      transitionIn = transitionIn,
      transitionOut = transitionOut,
    )
}

package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.media3.internal.preview.HELD_WITHOUT_REFERENCE
import dev.jordond.filmstrip.media3.internal.preview.MEDIA3_DROPS_IN_A_ROW
import dev.jordond.filmstrip.transform.internal.SHUTTER_REACH
import io.kotest.matchers.collections.shouldContainExactly
import kotlin.math.floor
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class LostFramesTest {
  @Test
  fun framesWithinReachAreAllBlurred() =
    eachRate { rate ->
      val apart = furthestKept(rate)
      judge(rate, List(4) { it * apart }) shouldContainExactly List(4) { Judged.Blurred }
    }

  @Test
  fun aFramePastTheReachIsHeld() =
    eachRate { rate ->
      val lost = furthestKept(rate) + 1
      judge(rate, listOf(0, lost, lost + 1)) shouldContainExactly
        listOf(Judged.Blurred, Judged.Held, Judged.Blurred)
    }

  @Test
  fun framesLostInARowAreHeldUpToTheLimitThenLetThrough() =
    eachRate { rate ->
      val lost = furthestKept(rate) + 1
      judge(rate, List(HELD_WITHOUT_REFERENCE + 3) { it * lost }) shouldContainExactly
        listOf(Judged.Blurred) + List(HELD_WITHOUT_REFERENCE) { Judged.Held } + Judged.LetThrough + Judged.Held
    }

  @Test
  fun aBlurredFrameStartsTheCountAgain() =
    eachRate { rate ->
      val lost = furthestKept(rate) + 1
      val first = List(HELD_WITHOUT_REFERENCE + 1) { it * lost }
      val again = List(HELD_WITHOUT_REFERENCE + 1) { first.last() + 1 + it * lost }
      val held = List(HELD_WITHOUT_REFERENCE) { Judged.Held }
      judge(rate, first + again) shouldContainExactly
        listOf(Judged.Blurred) + held + Judged.Blurred + held
    }

  @Test
  fun theLastFrameHasNoneToWaitFor() =
    eachRate { rate ->
      judge(rate, listOf(0, FRAMES - 1)) shouldContainExactly listOf(Judged.Blurred, Judged.LetThrough)
    }

  @Test
  fun aFrameDrawnAgainIsJudgedOnce() =
    eachRate { rate ->
      val lost = furthestKept(rate) + 1
      judge(rate, listOf(0, lost, lost, 2 * lost)) shouldContainExactly
        listOf(Judged.Blurred, Judged.Held, Judged.Held, Judged.Held)
    }

  @Test
  fun aClipThatOpensPastItsFirstFrameHasNothingToMeasureFrom() =
    eachRate { rate ->
      judge(rate, listOf(0, 1)) shouldContainExactly listOf(Judged.Blurred, Judged.Blurred)
      judge(rate, listOf(1, 2)) shouldContainExactly listOf(Judged.Held, Judged.Blurred)
    }

  @Test
  fun theFrameStandingBeforeThePlayIsMeasuredFrom() =
    eachRate { rate ->
      val time = frameTime(rate)
      val lost = furthestKept(rate) + 1
      lostFrames(listOf(time * 5), time, FRAMES, standing = time * 4).map { it.judged } shouldContainExactly
        listOf(Judged.Blurred)
      lostFrames(listOf(time * (4 + lost)), time, FRAMES, standing = time * 4).map { it.judged } shouldContainExactly
        listOf(Judged.Held)
    }

  @Test
  fun theSharpFramesTheCiRunsShowedAreLetThrough() {
    letThrough(listOf(38, 45, 52)) shouldContainExactly listOf(52)
    letThrough(listOf(27, 29, 34, 48, 54)) shouldContainExactly listOf(54)
    letThrough(listOf(29, 40, 48)) shouldContainExactly listOf(48)
  }

  private fun letThrough(slots: List<Int>): List<Int> =
    lostFrames(slots.map { frameTime(FIXTURE_FRAME_RATE) * it }, frameTime(FIXTURE_FRAME_RATE), FRAMES)
      .filter { it.judged == Judged.LetThrough }
      .map { it.index }

  private fun judge(
    rate: Int,
    frames: List<Int>,
  ): List<Judged> = lostFrames(frames.map { frameTime(rate) * it }, frameTime(rate), FRAMES).map { it.judged }

  private fun eachRate(body: (Int) -> Unit) = listOf(SLOWER_RATE, FIXTURE_FRAME_RATE).forEach(body)

  private fun furthestKept(rate: Int): Int =
    maxOf(MEDIA3_DROPS_IN_A_ROW + 1, floor(SHUTTER_REACH / frameTime(rate) + ROUNDING).toInt())

  private fun frameTime(rate: Int): Duration = 1.seconds / rate

  private companion object {
    const val FRAMES = 60
    const val ROUNDING = 1e-6
  }
}

@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.videoSlots
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.test.Test
import kotlin.time.Duration

@OptIn(ExperimentalFilmstripApi::class)
class BrowserDissolveExportMediaTest : BrowserDissolveExportCase() {
  @Test
  fun theExportWritesOneFramePerVideoSlot() =
    runTest {
      val run = twoClips()

      run.frames.size.toLong() shouldBe run.plan.videoSlots
    }

  @Test
  fun aMiddleSlotOfTheWindowReadsTheSharedMixOfBothSourcesFrames() =
    runTest {
      val run = twoClips()

      run.assertWindow(into = 1, k = MIDDLE_OF_FIVE, where = "the middle")
    }

  @Test
  fun theSlotsAroundTheWindowAreEachSidesAlone() =
    runTest {
      val run = twoClips()
      val edge = run.edgeInto(1)

      run.assertPure(outgoing = 0, slot = edge.slots.first - 1, where = "the slot before")
      run.assertPure(outgoing = 1, slot = edge.slots.last + 1, where = "the slot after")
    }

  @Test
  fun theWindowsLastSlotShowsTheIncomingClipAndReadsTheOutgoingOneThroughTheEnd() =
    runTest {
      val run = twoClips()
      val edge = run.edgeInto(1)

      run.assertPure(outgoing = 1, slot = edge.slots.last, where = "the window's last slot")
    }

  @Test
  fun aTransitionOutOnTheIncomingClipEndsTheExportOnTheColour() =
    runTest {
      val fade = Transition(TransitionKind.Dissolve, WINDOW)
      val tail = Transition(TransitionKind.Dissolve, TAIL)
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(clipA()), Clip(clipB()).withTransitionIn(fade).withTransitionOut(tail)))),
          audio = AudioSpec.Remove,
          fill = Fill.Solid(FILL),
        )
      val run = runOf(composition)
      val out =
        run.plan.tracks
          .first()
          .clips[1]
          .transitionOut
          .shouldNotBeNull()

      val last = run.frames.last().at(MIDDLE, MIDDLE)
      withClue("the last frame read $last where the fill is ${rgbOf(FILL.argb)}") {
        last.isNear(rgbOf(FILL.argb), ENCODE) shouldBe true
      }
      val slot = out.slots.first + 1
      val weight = transitionProgressAt(slot, out.slots, out.easing)
      val expected = dissolvedRgb(run.sourceRead(1, slot), rgbOf(FILL.argb), weight)
      withClue("slot $slot read ${run.frames.read(slot)} where the shared mix toward the fill is $expected") {
        run.frames.read(slot).isNear(expected, ENCODE) shouldBe true
      }
      run.assertWindow(into = 1, k = MIDDLE_OF_FIVE, where = "the window before the tail")
    }

  @Test
  fun twoDissolvesInARowEachReadTheSharedMix() =
    runTest {
      val fade = Transition(TransitionKind.Dissolve, WINDOW)
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(clipA()), Clip(clipB()).withTransitionIn(fade), Clip(clipC()).withTransitionIn(fade))),
            ),
          audio = AudioSpec.Remove,
        )
      val run = runOf(composition)

      run.frames.size.toLong() shouldBe run.plan.videoSlots
      run.assertWindow(into = 1, k = MIDDLE_OF_FIVE, where = "the first window")
      run.assertWindow(into = 2, k = MIDDLE_OF_FIVE, where = "the second window")
      val first = run.edgeInto(1)
      val second = run.edgeInto(2)
      first.slots.last + 1 shouldBe second.slots.first
      run.assertPure(outgoing = 2, slot = second.slots.last + 1, where = "after the second")
    }

  @Test
  fun aClipWithATransitionOnBothEndsShorterThanTheTwoWindowsIsRefusedByThePlanner() =
    runTest {
      val fade = Transition(TransitionKind.Dissolve, WINDOW)
      val composition =
        Composition(
          tracks =
            listOf(
              Track(
                listOf(
                  Clip(clipA()),
                  Clip(
                    clipB(),
                  ).withTransitionIn(fade).withTransitionOut(Transition(TransitionKind.Dissolve, WINDOW * 2)),
                ),
              ),
            ),
          audio = AudioSpec.Remove,
        )

      val verdict = webCodecsFilmstrip().plan(composition, SPEC)

      val reasons = verdict.shouldBeInstanceOf<Verdict.Incapable>().reasons.map { it.message }
      withClue("the refusal read $reasons") {
        reasons.single() shouldContain "together run longer than the clip"
      }
    }

  @Test
  fun aLoopingPrimaryDissolvesBetweenItsPasses() =
    runTest {
      val fade = Transition(TransitionKind.Dissolve, LOOP_WINDOW)
      val composition =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(clipA()).withTransitionIn(fade)), looping = true),
              Track(listOf(Clip(clipC(BED_FRAMES))), content = TrackContent.Audio),
            ),
          audio = AudioSpec.Remove,
        )
      val run = runOf(composition)
      val passes =
        run.plan.tracks
          .first()
          .clips

      withClue("the loop laid ${passes.size} passes") { (passes.size >= 3) shouldBe true }
      run.frames.size.toLong() shouldBe run.plan.videoSlots
      run.assertWindow(into = 1, k = 1, where = "the first pass joining")
      run.assertWindow(into = 2, k = 1, where = "the second pass joining")
    }

  @Test
  fun aRampedClipDissolvesAtTheSourceTimesTheSharedFunctionNames() =
    runTest {
      val ramp = ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, 1.0), SpeedPoint(SLOT * FRAMES, RAMP_END)))
      val fade = Transition(TransitionKind.Dissolve, WINDOW)
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(clipA()), Clip(clipB(), speed = ramp).withTransitionIn(fade)))),
          audio = AudioSpec.Remove,
        )
      val run = runOf(composition)

      run.frames.size.toLong() shouldBe run.plan.videoSlots
      val ramped =
        run.plan.tracks
          .first()
          .clips[1]
      withClue("the ramp left the clip as long as it was, so it ramps nothing") {
        (ramped.outputDuration < SLOT * FRAMES) shouldBe true
      }
      run.assertWindow(into = 1, k = MIDDLE_OF_FIVE, where = "the ramped window")
    }
}

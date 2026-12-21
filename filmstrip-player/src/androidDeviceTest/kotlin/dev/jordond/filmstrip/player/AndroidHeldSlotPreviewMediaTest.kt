package dev.jordond.filmstrip.player

import android.view.SurfaceView
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class AndroidHeldSlotPreviewMediaTest {
  @Test
  fun aSeekIntoAHoldDrawsThatSlotAtHalfSpeed() = onHeldSurface(Case.Half) { rig -> rig.seekAndShow(rig.repeatSlot()) }

  @Test
  fun aSeekIntoAHoldDrawsThatSlotAtAQuarterSpeed() =
    onHeldSurface(Case.Quarter) { rig -> rig.seekAndShow(rig.repeatSlot()) }

  @Test
  fun aSeekIntoAHoldOfASlowerSourceDrawsThatSlot() =
    onHeldSurface(Case.Slower) { rig -> rig.seekAndShow(rig.repeatSlot()) }

  @Test
  fun aSeekToTheSlotAHeldSampleIsFirstWrittenOnDrawsThatSlot() =
    onHeldSurface(Case.Half) { rig -> rig.seekAndShow(rig.firstSlot()) }

  @Test
  fun aSeekIntoTheHoldAtTheStartOfTheClipDrawsThatSlot() = onHeldSurface(Case.Half) { rig -> rig.seekAndShow(1) }

  @Test
  fun aSeekIntoEachOfTheOpeningHoldsAtAQuarterSpeedDrawsThatSlot() =
    onHeldSurface(Case.Quarter) { rig ->
      (1..8).forEach { rig.seekAndShow(it) }
      rig.seekAndShow(0)
    }

  @Test
  fun aSeekIntoTheHoldAtTheEndOfTheClipDrawsThatSlot() =
    onHeldSurface(Case.Half) { rig -> rig.seekAndShow(rig.lastSlot()) }

  @Test
  fun aSeekFromOneRepeatToAnotherOfTheSameHoldDrawsEachOfThem() =
    onHeldSurface(Case.Quarter) { rig ->
      val first = rig.firstSlot()
      rig.seekAndShow(first + 1)
      rig.seekAndShow(first + 2)
      rig.seekAndShow(first + 1)
    }

  @Test
  fun steppingForwardAcrossAHoldDrawsEverySlotOfIt() =
    onHeldSurface(Case.Half) { rig ->
      val first = rig.firstSlot()
      rig.seekAndShow(first)
      (1..STEPS).forEach { rig.stepAndShow(first + it) }
    }

  @Test
  fun steppingBackAcrossAHoldDrawsEverySlotOfIt() =
    onHeldSurface(Case.Half) { rig ->
      val last = rig.firstSlot() + STEPS
      rig.seekAndShow(last)
      (1..STEPS).forEach { rig.stepAndShow(last - it, forward = false) }
    }

  @Test
  fun aScrubOntoARepeatDrawsThatSlot() =
    onHeldSurface(Case.Half) { rig ->
      rig.ready()
      rig.player.beginScrub()
      rig.seekAndSettle(rig.repeatSlot(), SeekAccuracy.Nearest)
      rig.player.endScrub()
      rig.settle(rig.repeatSlot())

      rig.shouldShow(rig.repeatSlot())
    }

  @Test
  fun aPlayAfterAScrubAndASeekIntoASlowedClipMovesTheClockOn() =
    onHeldSurface(Case.Half) { rig ->
      rig.ready()
      rig.player.beginScrub()
      rig.seekAndSettle(rig.firstSlot(), SeekAccuracy.Nearest)
      rig.seekAndSettle(rig.repeatSlot(), SeekAccuracy.Nearest)
      rig.player.endScrub()
      val middle = rig.lastSlot() / 2
      rig.seekAndSettle(middle)

      rig.player.play()

      val past = rig.slotTime(middle + PLAYED_ON)
      awaitOrFail("the clock to move on from slot $middle, which reads ${rig.player.currentPosition()}") {
        rig.player.currentPosition() >= past
      }
    }

  @Test
  fun aSeekIntoAHoldFollowedByAPlayDrawsTheSlotsAfterIt() =
    onHeldSurface(Case.Half) { rig ->
      rig.ready()
      val slot = rig.repeatSlot()
      rig.player.seekTo(rig.slotTime(slot), SeekAccuracy.Exact)
      val pictures = rig.picturesPlayingUntilPast(from = slot, past = slot + HOLD_PAST)

      rig.shouldHavePlayedOn(pictures, from = slot, reported = rig.reportedSlot(), seekLanding = true)
    }

  @Test
  fun aPlayFromAPausedRepeatDrawsTheSlotsAfterIt() =
    onHeldSurface(Case.Half) { rig ->
      val slot = rig.repeatSlot()
      rig.seekAndShow(slot)
      val pictures = rig.picturesPlayingUntilPast(from = slot, past = slot + HOLD_PAST)

      rig.shouldHavePlayedOn(pictures, from = slot, reported = rig.reportedSlot())
    }

  @Test
  fun aScrubAcrossAHoldDrawsEachSlotWithoutShowingTheSampleBefore() =
    onHeldSurface(Case.Half) { rig ->
      rig.ready()
      val first = rig.firstSlot()
      val before = rig.exportAt(first - 1)
      val offsets = mutableListOf<Int>()
      val pictures =
        rig.picturesDuring {
          rig.player.beginScrub()
          (0..STEPS).forEach {
            rig.seekAndSettle(first + it)
            offsets += rig.nearestOffset(first + it)
          }
          rig.player.endScrub()
        }
      withClue("the surface was nearest these offsets from each step's slot, from slot $first") {
        offsets shouldBe List(STEPS + 1) { 0 }
      }
      rig.settle(first + STEPS)
      rig.shouldShow(first + STEPS)

      pictures.forEachIndexed { index, picture ->
        assertFramesDiffer(
          before,
          picture,
          MIN_PSNR_DB,
          MIN_SSIM,
          "picture $index of ${pictures.size} drawn across the scrub is the sample before the hold, slot ${first - 1}",
        )
      }
    }

  @Test
  fun aFrameReadAtARepeatAgreesWithTheSurface() =
    onHeldSurface(Case.Half) { rig ->
      val slot = rig.repeatSlot()
      rig.seekAndShow(slot)

      val read =
        rig.engine.readback
          .awaitFrame(rig.slotTime(slot))
          .asTestFrame()

      assertFramesSimilar(rig.exportAt(slot), read, MIN_PSNR_DB, MIN_SSIM, "the frame read is not the slot's export")
      assertFramesSimilar(read, rig.view.copyPixels(FIXTURE_FRAME), MIN_PSNR_DB, MIN_SSIM, "the surface differs")
    }

  @Test
  fun aSeekToAnyFrameOfAClipThatHoldsNothingDrawsThatSlot() =
    onHeldSurface(Case.Full) { rig ->
      rig.seekAndShow(FIRST_SLOT)
      rig.seekAndShow(FIRST_SLOT + 1)
      rig.stepAndShow(FIRST_SLOT + 2)
    }

  @Test
  fun aSlowedClipPresentsTheRepeatsOfEachHeldSample() =
    onHeldSurface(Case.Half) { rig ->
      val log = rig.framesHandedPlayingToTheEnd()
      val inClip = log.frames.filter { rig.slotOf(it) < rig.frames.size }
      val handed = inClip.map { rig.slotOf(it) }.toSet()
      val repeats = rig.frames.indices.filter { it > 0 && rig.frames[it] == rig.frames[it - 1] }
      val missing = (1 until rig.frames.size).filter { it !in handed }
      val offGrid = inClip.filter { it.presentationTimeUs != rig.slotTime(rig.slotOf(it)).inWholeMicroseconds }

      withClue(
        "media3 dropped ${log.dropped}, slots missing $missing, off the slot grid ${offGrid.size}, of ${rig.frames.size} slots, handed $handed",
      ) {
        handed.isEmpty() shouldBe false
        repeats.isEmpty() shouldBe false
        offGrid.shouldBeEmpty()
        inClip.size shouldBe handed.size
        if (!lateFramesDropUnreported) missing.size shouldBe log.dropped
      }
    }

  @Test
  fun aSlowedClipWithItsAudioMutedPlaysToItsEnd() =
    onHeldSurfaceOf(Case.Half, { source, effects -> Case.Half.edit(source, effects, AudioLevel.Mute) }) { rig ->
      rig.ready()

      rig.player.play()

      awaitOrFail("the muted slowed clip to play to its end") { rig.player.state.value.status == PlaybackStatus.Ended }
    }

  @Test
  fun aParameterChangedWhilePausedOnTheFirstSlotOfAHoldRedrawsThatSlot() =
    onHeldSurface(Case.Half) { rig ->
      rig.seekAndShow(rig.firstSlot())
      val brighter = rig.brighter()

      rig.redrawnShows(rig.firstSlot(), brighter)
    }

  @Test
  fun aParameterChangedWhilePausedOnARepeatRedrawsThatRepeat() =
    onHeldSurface(Case.Half) { rig ->
      val slot = rig.repeatSlot()
      rig.seekAndShow(slot)
      val brighter = rig.brighter()

      rig.redrawnShows(slot, brighter)
    }
}

private const val PLAYED_ON = 15

package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.test.assertFramesSimilar
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.time.Duration

class AndroidPausePositionMediaTest {
  @Test
  fun aFullSpeedClipPausedAtSeveralPointsShowsTheSlotItReports() =
    onHeldSurface(Case.Full) { rig -> PAUSE_POINTS.forEach { rig.pausedAt(it) } }

  @Test
  fun aSlowedClipPausedAtSeveralPointsShowsTheSlotItReports() =
    onHeldSurface(Case.Half) { rig -> PAUSE_POINTS.forEach { rig.pausedAt(it) } }

  @Test
  fun aSlowerSourcePausedAtSeveralPointsShowsTheSlotItReports() =
    onHeldSurface(Case.Slower) { rig -> PAUSE_POINTS.forEach { rig.pausedAt(it) } }

  @Test
  fun aPausePastTheBoundaryBetweenTwoClipsShowsTheSlotItReports() =
    onHeldSurface(Case.Slower) { rig -> rig.pausedAt(BOUNDARY_SLOT) }

  @Test
  fun aPauseThenAStepEachWayLandsOnTheNeighboursOfTheSlotShown() =
    onHeldSurface(Case.Half) { rig ->
      val shown = rig.pausedAt(PAUSE_POINTS.first())

      rig.stepAndShow(shown + 1)
      rig.stepAndShow(shown, forward = false)
      rig.stepAndShow(shown - 1, forward = false)
    }

  @Test
  fun aScrubRightAfterAPauseDrawsTheSlotAskedForAndReportsIt() =
    onHeldSurface(Case.Half) { rig ->
      SCRUB_PAUSE_POINTS.forEach { past ->
        val shown = rig.playThenPause(past)

        rig.player.beginScrub()
        rig.scrubTwiceAhead(shown)
      }
    }

  @Test
  fun aScrubBegunWhilePlayingDrawsTheSlotAskedForAndReportsIt() =
    onHeldSurface(Case.Half) { rig ->
      SCRUB_PAUSE_POINTS.forEach { past ->
        rig.playPast(past)

        rig.player.beginScrub()
        rig.scrubTwiceAhead(rig.reportedSlot())
        rig.player.pause()
      }
    }

  @Test
  fun aPlayAskedForInAScrubRightAfterAPauseDrawsTheSlotAskedForAndReportsIt() =
    onHeldSurface(Case.Half) { rig ->
      SCRUB_PAUSE_POINTS.forEach { past ->
        val shown = rig.playThenPause(past)

        rig.player.beginScrub()
        rig.player.play()
        rig.scrubTwiceAhead(shown)
        rig.player.pause()
      }
    }

  @Test
  fun aScrubOfAPlayingPlayerPlaysOnUntilItsFirstSeekThenHoldsEachSlotUntilItEnds() =
    onHeldSurface(Case.Full) { rig ->
      rig.playPast(SCRUB_PAUSE_POINTS.first())

      rig.player.beginScrub()
      val begun = rig.reportedSlot()
      awaitOrFail("a scrub with no seek yet to play on past slot ${begun + LATER}") {
        rig.player.currentPosition() >= rig.slotTime(begun + LATER)
      }

      val asked = rig.reportedSlot() + SCRUB_AHEAD
      rig.seekAndSettle(asked)
      rig.shouldShow(asked)
      withClue("the playhead read ${rig.player.currentPosition()} a while after a scrub seek to slot $asked") {
        rig.reportedSlot() shouldBe asked
      }
      rig.player.state.value.playWhenReady shouldBe true
      rig.player.state.value.isPlaying shouldBe true

      rig.player.endScrub()
      awaitOrFail("playback to carry on past slot ${asked + LATER} once the scrub ended") {
        rig.player.currentPosition() >= rig.slotTime(asked + LATER)
      }
      rig.player.state.value.playWhenReady shouldBe true
      rig.player.pause()
    }

  private suspend fun HeldRig.scrubTwiceAhead(from: Int) {
    seekAndSettle(from + SCRUB_AHEAD)
    shouldShow(from + SCRUB_AHEAD)
    seekAndSettle(from + 2 * SCRUB_AHEAD + 1)
    shouldShow(from + 2 * SCRUB_AHEAD + 1)
    player.endScrub()
  }

  @Test
  fun aFrameReadAtTheReportedPositionIsTheOneOnTheSurface() =
    onHeldSurface(Case.Half) { rig ->
      val shown = rig.pausedAt(PAUSE_POINTS.first())

      val read =
        rig.engine.readback
          .awaitFrame(rig.slotTime(shown))
          .asTestFrame()

      assertFramesSimilar(read, rig.view.copyPixels(FIXTURE_FRAME), MIN_PSNR_DB, MIN_SSIM, "the frame read differs")
    }

  @Test
  fun aPlayRightAfterAPauseNeverReadsBehindTheSlotShown() =
    onHeldSurface(Case.Full) { rig -> playedFrom(rig, rig.pausedAt(PAUSE_POINTS.first())) }

  @Test
  fun aPlayFromAPausedRepeatOfASlowerSourceNeverReadsBehindTheSlotShown() =
    onHeldSurface(Case.Slower) { rig ->
      val shown = rig.repeatSlot()
      rig.seekAndShow(shown)

      playedFrom(rig, shown)
    }

  @Test
  fun aPlayFromAPausedRepeatOfASlowedClipNeverReadsBehindTheSlotShown() =
    onHeldSurface(Case.Half) { rig ->
      val shown = rig.repeatSlot()
      rig.seekAndShow(shown)

      playedFrom(rig, shown)
    }

  @Test
  fun aPlayAndPauseWithNoSurfaceLeavesThePlayheadPastTheFrameLastDrawn() =
    onHeldSurface(Case.Full) { rig ->
      val shown = rig.pausedAt(PAUSE_POINTS.first())
      rig.attachment.shouldNotBeNull().cancel()

      rig.player.play()
      awaitOrFail("the playhead to pass slot ${shown + LATER}") {
        rig.player.currentPosition() >= rig.slotTime(shown + LATER)
      }
      rig.player.pause()
      delay(SETTLE)

      withClue("the playhead read ${rig.player.currentPosition()} after a surfaceless play and pause from $shown") {
        rig.player.currentPosition() shouldBeGreaterThanOrEqualTo rig.slotTime(shown + LATER)
      }
    }

  @Test
  fun aSurfaceDetachedAndAttachedAfterAPauseShowsTheSameSlotAndReportsIt() =
    onHeldSurface(Case.Half) { rig ->
      PAUSE_POINTS.forEach { past ->
        val shown = rig.pausedAt(past)
        val reported = rig.player.currentPosition()

        rig.reattach {
          withClue("the playhead with no surface, after a pause that read $reported") {
            rig.player.currentPosition() shouldBe reported
          }
        }

        rig.shouldShow(shown)
        withClue("the playhead once the surface was handed back, after a pause that read $reported") {
          rig.player.currentPosition() shouldBe reported
        }
      }
    }

  private suspend fun CoroutineScope.playedFrom(
    rig: HeldRig,
    shown: Int,
  ) {
    val readings = CopyOnWriteArrayList<Duration>()
    val reader = launch { rig.player.positionFlow(Duration.ZERO).collect { readings += it } }

    rig.player.play()
    awaitOrFail("the playhead to pass slot ${shown + 2}") { rig.player.currentPosition() >= rig.slotTime(shown + 2) }
    rig.player.pause()
    reader.cancel()

    withClue("the playhead read ${readings.toList()} after a play from slot $shown") {
      readings.forEach { it shouldBeGreaterThanOrEqualTo rig.slotTime(shown) }
    }
  }

  private suspend fun HeldRig.pausedAt(past: Int): Int {
    val reported = playThenPause(past)
    shouldShow(reported)
    return reported
  }

  private companion object {
    val PAUSE_POINTS = listOf(12, 25, 41)
    const val BOUNDARY_SLOT = 16
    val SCRUB_PAUSE_POINTS = listOf(2, 4, 6)
    const val SCRUB_AHEAD = 4
    const val LATER = 3
  }
}

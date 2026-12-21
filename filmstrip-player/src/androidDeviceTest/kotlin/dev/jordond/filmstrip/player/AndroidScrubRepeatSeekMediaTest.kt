package dev.jordond.filmstrip.player

import kotlin.test.Test

class AndroidScrubRepeatSeekMediaTest {
  @Test
  fun aScrubSeekLandingOnTheKeyFrameThePreviewRestsOnWithPlayAskedLandsAndSoDoesTheSeekAfterIt() {
    onHeldSurface(Case.Half) { rig ->
      val shown = rig.playThenPause(PAUSE_PAST)
      val first =
        (shown + 1 until rig.lastSlot() - APART).first { slot ->
          val lands = rig.nearestSlotOf(slot)
          lands > slot + APART && rig.nearestSlotOf(slot + APART) == lands
        }

      rig.player.beginScrub()
      rig.player.play()
      listOf(first, first + APART, shown + 1).forEach { slot ->
        val landed = rig.seeksCompleted
        rig.player.seekTo(rig.slotTime(slot), SeekAccuracy.Exact)
        awaitOrFail("the scrub seek to slot $slot to land, the playhead reads ${rig.reportedSlot()}") {
          rig.seeksCompleted > landed
        }
      }
      rig.player.endScrub()
      rig.player.pause()
    }
  }

  private companion object {
    const val PAUSE_PAST = 2
    const val APART = 2
  }
}

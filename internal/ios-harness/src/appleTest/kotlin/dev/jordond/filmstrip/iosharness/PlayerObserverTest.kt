package dev.jordond.filmstrip.iosharness

import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.Foundation.NSURL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@OptIn(ExperimentalForeignApi::class)
class PlayerObserverTest {
  @Test
  fun survivesRapidItemReplacement() {
    val states = mutableListOf<PlayerState>()
    val player = AVPlayer()
    val observer = PlayerObserver(player) { states += it }
    val baseline = 2

    try {
      assertEquals(baseline, observer.notifications, "expected one Initial notification per player key")

      repeat(REPLACEMENTS) { index ->
        observer.replaceItem(AVPlayerItem(uRL = NSURL(string = "file:///tmp/item-$index.mp4")))
        assertNotNull(states.last().itemStatus, "item status was not visible in the snapshot")
      }
      observer.replaceItem(null)

      assertEquals(
        baseline + REPLACEMENTS * 3 + 1,
        observer.notifications,
        "expected three notifications per replacement plus one for the final clear",
      )
      assertEquals(observer.notifications, states.size, "every notification should reach onState")
      assertNull(states.last().itemStatus, "the cleared item is still in the snapshot")
    } finally {
      observer.dispose()
    }
  }

  private companion object {
    const val REPLACEMENTS = 100
  }
}

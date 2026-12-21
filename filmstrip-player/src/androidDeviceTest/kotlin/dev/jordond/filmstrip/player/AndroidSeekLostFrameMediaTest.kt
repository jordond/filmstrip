package dev.jordond.filmstrip.player

import android.os.Handler
import android.os.Looper
import androidx.media3.common.util.Clock
import androidx.media3.common.util.HandlerWrapper
import androidx.media3.exoplayer.PlayerMessage
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test

class AndroidSeekLostFrameMediaTest {
  @Test
  fun aScrubSeekWhoseFlushReachesThePlaybackThreadLateStillLandsAndSoDoesTheNextSeek() {
    val lagMs = AtomicLong(0)
    onHeldSurface(Case.Half, tunePlayer = { setClock(LateMessageClock(lagMs)) }) { rig ->
      val shown = rig.playThenPause(PAUSE_PAST)

      rig.player.beginScrub()
      rig.player.play()
      repeat(SEEKS) { seek ->
        val lag = LAGS_MS[seek % LAGS_MS.size]
        val slot = shown + (seek + 1) * SCRUB_AHEAD
        val landed = rig.seeksCompleted
        lagMs.set(lag)
        rig.player.seekTo(rig.slotTime(slot), SeekAccuracy.Exact)
        lagMs.set(0)
        awaitOrFail("scrub seek $seek to slot $slot to land, its flush sent $lag ms behind it") {
          rig.seeksCompleted > landed
        }
      }
      rig.scrubAndShow(shown + (SEEKS + 1) * SCRUB_AHEAD)
      rig.player.endScrub()
      rig.player.pause()
    }
  }

  private companion object {
    val LAGS_MS = listOf(1L, 2L, 3L, 5L, 8L, 12L, 16L, 20L)
    const val SEEKS = 10
    const val PAUSE_PAST = 2
    const val SCRUB_AHEAD = 4
  }
}

private class LateMessageClock(
  private val lagMs: AtomicLong,
) : Clock by Clock.DEFAULT {
  override fun createHandler(
    looper: Looper,
    callback: Handler.Callback?,
  ): HandlerWrapper = LateMessageHandler(Clock.DEFAULT.createHandler(looper, callback), lagMs)
}

private class LateMessageHandler(
  private val handler: HandlerWrapper,
  private val lagMs: AtomicLong,
) : HandlerWrapper by handler {
  override fun obtainMessage(
    what: Int,
    obj: Any?,
  ): HandlerWrapper.Message {
    val lag = lagMs.get()
    if (lag > 0 && obj is PlayerMessage && Looper.myLooper() != handler.looper) Thread.sleep(lag)
    return handler.obtainMessage(what, obj)
  }
}

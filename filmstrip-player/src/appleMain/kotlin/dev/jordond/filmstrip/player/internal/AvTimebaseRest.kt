package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import platform.CoreFoundation.CFRetain
import platform.CoreMedia.CMTimebaseGetRate
import platform.CoreMedia.CMTimebaseGetTime
import platform.CoreMedia.CMTimebaseRef
import platform.CoreMedia.kCMTimebaseNotification_EffectiveRateChanged
import platform.Foundation.CFBridgingRelease
import kotlin.time.Duration

internal interface ClockRest {
  fun await(onRest: (Duration) -> Unit)

  fun cancel()
}

@OptIn(ExperimentalForeignApi::class)
internal class AvTimebaseRest(
  private val scope: CoroutineScope,
  private val boundary: AvCallbackBoundary,
  private val timebase: () -> CMTimebaseRef?,
  private val itemTime: () -> Duration,
) : ClockRest {
  private var onRest: ((Duration) -> Unit)? = null
  private var watched: CMTimebaseRef? = null
  private var observer: AvNotificationObserver? = null

  override fun await(onRest: (Duration) -> Unit) {
    cancel()
    val clock = timebase()
    if (clock == null) {
      onRest(itemTime())
      return
    }
    this.onRest = onRest
    watched = clock
    observer =
      AvNotificationObserver(RATE_CHANGED, CFBridgingRelease(CFRetain(clock)), boundary) {
        scope.launch { check(clock) }
      }
    check(clock)
  }

  override fun cancel() {
    observer?.dispose()
    observer = null
    watched = null
    onRest = null
  }

  private fun check(clock: CMTimebaseRef) {
    if (clock != watched || CMTimebaseGetRate(clock) != 0.0) return
    val rest = onRest ?: return
    val at = CMTimebaseGetTime(clock).toDuration()
    cancel()
    rest(at)
  }

  private companion object {
    val RATE_CHANGED: String = CFBridgingRelease(CFRetain(kCMTimebaseNotification_EffectiveRateChanged)) as String
  }
}

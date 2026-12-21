package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.addBoundaryTimeObserverForTimes
import platform.AVFoundation.removeTimeObserver
import platform.AVFoundation.valueWithCMTime
import platform.Foundation.NSValue
import platform.darwin.dispatch_queue_t

@OptIn(ExperimentalForeignApi::class)
internal class AvLoopRangeController(
  private val scope: CoroutineScope,
  private val player: AVPlayer,
  private val callbackQueue: dispatch_queue_t,
  private val resolved: () -> ResolvedComposition?,
  private val guard: WrapGuard,
  private val boundary: AvCallbackBoundary,
  private val onBoundary: () -> Unit,
) {
  private var token: Any? = null

  var range: TimeRange? = null
    private set

  fun set(range: TimeRange?) {
    if (range != this.range) guard.rangeChanged()
    this.range = range
    arm()
  }

  fun wrap(): LoopWrap? {
    val range = range ?: return null
    val resolved = resolved() ?: return null
    return loopWrapOf(range, resolved.duration, resolved.frameRate)
  }

  fun arm() {
    dispose()
    val wrap = wrap()?.takeUnless { it.reachesEnd } ?: return

    token =
      player.addBoundaryTimeObserverForTimes(listOf(NSValue.valueWithCMTime(wrap.at.toCMTime())), callbackQueue) {
        boundary.guard {
          scope.launch { onBoundary() }
        }
      }
  }

  fun dispose() {
    token?.let { player.removeTimeObserver(it) }
    token = null
  }
}

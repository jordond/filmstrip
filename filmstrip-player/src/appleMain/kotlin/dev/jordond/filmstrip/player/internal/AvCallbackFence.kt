package dev.jordond.filmstrip.player.internal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_t
import kotlin.coroutines.resume

@OptIn(ExperimentalForeignApi::class)
internal class AvCallbackFence(
  private val scope: CoroutineScope,
  private val callbackQueue: dispatch_queue_t,
  private val seeks: AvSeekCoordinator,
  private val awaitStopReported: suspend () -> Unit,
) {
  val unansweredSeeks: Int get() = seeks.unansweredSeeks

  suspend fun awaitDrained() {
    do {
      val counted = seeks.countedSeeks
      seeks.awaitAnswered()
      echoThrough(callbackQueue)
      echoThrough(dispatch_get_main_queue())
      scope.launch { }.join()
      awaitStopReported()
    } while (seeks.countedSeeks != counted)
  }

  private suspend fun echoThrough(queue: dispatch_queue_t) {
    suspendCancellableCoroutine { echoed -> dispatch_async(queue) { echoed.resume(Unit) } }
  }
}

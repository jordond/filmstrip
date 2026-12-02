package dev.jordond.filmstrip.player.internal

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal class Media3CallbackFence(
  private val scope: CoroutineScope,
  val handler: Handler,
  val playbackLooper: () -> Looper?,
  private val seekInFlight: () -> Boolean,
) {
  suspend fun awaitDrained() {
    val engine = checkNotNull(scope.coroutineContext[Job])
    do {
      echoThrough(handler, Media3LoopRangeController.MIRROR_INTERVAL_MS)
      playbackLooper()?.let { echoThrough(Handler(it), delayMs = 0) }
      echoThrough(handler, Media3LoopRangeController.MIRROR_INTERVAL_MS)
      val running = engine.children.toList()
      running.joinAll()
    } while (running.isNotEmpty() || seekInFlight())
  }

  private suspend fun echoThrough(
    target: Handler,
    delayMs: Long,
  ) {
    suspendCancellableCoroutine { echoed ->
      val sentinel = Runnable { echoed.resume(Unit) }
      if (!target.postDelayed(sentinel, delayMs)) echoed.resume(Unit)
      echoed.invokeOnCancellation { target.removeCallbacks(sentinel) }
    }
  }
}

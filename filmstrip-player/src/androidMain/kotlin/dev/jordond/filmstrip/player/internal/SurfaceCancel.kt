package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.Cancellable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Cancels a raw surface attachment and waits for the engine to let go of the surface.
 *
 * [detach] posts the detach to the engine thread and calls the callback it is given once the engine has cleared the
 * surface. The wait is skipped when the caller is on the engine thread, which would only wait on itself, and it ends
 * after [bound] when the engine never answers. Either way the detach has been posted and still runs.
 *
 * @param onEngineThread Whether the caller runs on the engine thread.
 * @param bound The longest the caller waits for the engine.
 * @param detach Posts the detach and hands the engine the callback to run once the surface is cleared.
 * @return whether the engine had cleared the surface when this returned.
 */
internal fun cancelSurfaceAttachment(
  onEngineThread: Boolean,
  bound: Duration,
  detach: (cleared: () -> Unit) -> Unit,
): Boolean {
  val cleared = CountDownLatch(1)
  detach(cleared::countDown)
  if (onEngineThread) return cleared.count == 0L
  return cleared.await(bound.inWholeMilliseconds, TimeUnit.MILLISECONDS)
}

/**
 * How long a cancel waits for the engine to let go of its surface.
 */
internal val SURFACE_CLEAR_TIMEOUT: Duration = 3.seconds

/**
 * The handle of a raw surface attachment, whose cancel waits as [cancelSurfaceAttachment] does.
 *
 * @param onEngineThread Reads whether the caller of the cancel runs on the engine thread.
 * @param detach Posts the detach, as for [cancelSurfaceAttachment].
 */
internal fun surfaceHandle(
  onEngineThread: () -> Boolean,
  detach: (cleared: () -> Unit) -> Unit,
): Cancellable =
  Cancellable {
    cancelSurfaceAttachment(onEngineThread(), SURFACE_CLEAR_TIMEOUT, detach)
  }

package dev.jordond.filmstrip.player.internal

import android.graphics.Bitmap
import dev.jordond.filmstrip.Cancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal class PreviewShutter(
  private val scope: CoroutineScope,
  private val timeout: Duration = FALLBACK_REVEAL,
  private val capture: SurfaceCapture = SurfaceCapture { target, onFrame -> target.capture(onFrame) },
) {
  private var listeners: List<(Bitmap?) -> Unit> = emptyList()
  private var fallback: Job? = null

  private var pass = 0

  /**
   * The frame to hold over the surface, or null while the live surface is what should be shown.
   */
  var still: Bitmap? = null
    private set

  /**
   * Freezes what [target] is showing until [reveal], or until [timeout] elapses.
   *
   * A null [target] means nothing is on screen to freeze, so the hold is skipped rather than left to
   * time out.
   *
   * @param onCaptured Runs once the surface has been read, whatever came back, and only while
   * this hold is still the standing one. Anything that disturbs the surface belongs here rather
   * than beside the call, since a capture is answered a few milliseconds later and would
   * otherwise read what the disturbance left behind. A hold that something else ended in the
   * meantime skips it, since the disturbance it carries was measured against a surface the
   * shutter no longer speaks for.
   */
  fun close(
    target: PreviewTarget?,
    onCaptured: () -> Unit = {},
  ) {
    reveal()
    if (target == null) {
      onCaptured()
      return
    }

    val taken = pass
    capture.capture(target) { frame ->
      scope.launch {
        if (taken != pass) return@launch
        frame?.let(::publish)
        onCaptured()
      }
    }
    fallback =
      scope.launch {
        delay(timeout)
        fallback = null
        reveal()
      }
  }

  /**
   * Drops the still, whether one was ever captured.
   */
  fun reveal() {
    pass++
    fallback?.cancel()
    fallback = null
    publish(null)
  }

  /**
   * Reports the still to [listener] until the handle is cancelled.
   *
   * [listener] is called at once with whatever is standing, so a host attaching mid-swap covers the
   * surface rather than waiting for the next one.
   *
   * @return a handle that stops the reports.
   */
  fun addListener(listener: (Bitmap?) -> Unit): Cancellable {
    listeners = listeners + listener
    listener(still)
    return Cancellable { listeners = listeners - listener }
  }

  /**
   * Drops the still and every listener. Idempotent.
   */
  fun dispose() {
    reveal()
    listeners = emptyList()
  }

  private fun publish(frame: Bitmap?) {
    if (still === frame) return
    still = frame
    listeners.forEach { it(frame) }
  }

  private companion object {
    val FALLBACK_REVEAL = 1.seconds
  }
}

internal fun interface SurfaceCapture {
  fun capture(
    target: PreviewTarget,
    onFrame: (Bitmap?) -> Unit,
  )
}

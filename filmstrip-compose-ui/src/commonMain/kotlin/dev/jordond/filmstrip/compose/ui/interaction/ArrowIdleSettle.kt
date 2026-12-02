package dev.jordond.filmstrip.compose.ui.interaction

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class ArrowIdleSettle(
  private val scope: CoroutineScope,
  private val gesture: ArrowScrubGesture,
  private val timeout: Duration = IDLE_TIMEOUT,
) {
  private var job: Job? = null

  fun ping() {
    job?.cancel()
    job =
      scope.launch {
        delay(timeout)
        gesture.end()
      }
  }

  fun cancel() {
    job?.cancel()
    job = null
  }

  internal companion object {
    val IDLE_TIMEOUT = 200.milliseconds
  }
}

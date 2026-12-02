package dev.jordond.filmstrip.compose.ui.interaction

import kotlin.time.Duration

internal class ArrowScrubGesture(
  private val onStart: () -> Unit,
  private val onSeek: (Duration) -> Unit,
  private val onEnd: () -> Unit,
) {
  private var isActive = false
  private var target: Duration = Duration.ZERO

  val isEngaged: Boolean
    get() = isActive

  fun advance(
    delta: Duration,
    currentPosition: () -> Duration,
    clamp: (Duration) -> Duration,
  ) {
    if (!isActive) {
      isActive = true
      onStart()
      target = currentPosition()
    }

    target = clamp(target + delta)
    onSeek(target)
  }

  fun end() {
    if (!isActive) return
    isActive = false
    onEnd()
  }
}

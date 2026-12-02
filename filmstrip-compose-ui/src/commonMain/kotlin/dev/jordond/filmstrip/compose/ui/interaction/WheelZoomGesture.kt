package dev.jordond.filmstrip.compose.ui.interaction

internal class WheelZoomGesture(
  private val onZoomIn: (focalX: Float) -> Unit,
  private val onZoomOut: (focalX: Float) -> Unit,
) {
  private var accumulated = 0f

  fun accumulate(
    delta: Float,
    focalX: Float,
  ) {
    if (!delta.isFinite()) return

    accumulated -= delta
    while (accumulated >= STEP_THRESHOLD) {
      onZoomIn(focalX)
      accumulated -= STEP_THRESHOLD
    }
    while (accumulated <= -STEP_THRESHOLD) {
      onZoomOut(focalX)
      accumulated += STEP_THRESHOLD
    }
  }

  fun reset() {
    accumulated = 0f
  }

  private companion object {
    const val STEP_THRESHOLD = 3f
  }
}

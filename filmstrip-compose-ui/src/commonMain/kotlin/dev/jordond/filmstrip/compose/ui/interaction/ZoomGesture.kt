package dev.jordond.filmstrip.compose.ui.interaction

internal class ZoomGesture(
  private val onZoomIn: (focalX: Float) -> Unit,
  private val onZoomOut: (focalX: Float) -> Unit,
) {
  private var accumulated = 1f

  fun accumulate(
    factor: Float,
    focalX: Float,
  ) {
    if (!factor.isFinite() || factor <= 0f) return

    accumulated *= factor
    while (accumulated >= STEP_THRESHOLD) {
      onZoomIn(focalX)
      accumulated /= STEP_THRESHOLD
    }
    while (accumulated <= 1f / STEP_THRESHOLD) {
      onZoomOut(focalX)
      accumulated *= STEP_THRESHOLD
    }
  }

  fun reset() {
    accumulated = 1f
  }

  private companion object {
    const val STEP_THRESHOLD = 2f
  }
}

package dev.jordond.filmstrip.compose.ui.interaction

import dev.jordond.filmstrip.compose.ui.geometry.TimelineScale
import kotlin.time.Duration

internal class ScrubGesture(
  private val scale: TimelineScale,
  private val scrollPx: () -> Float,
  private val sourceOffset: () -> Duration = { Duration.ZERO },
  private val onStart: () -> Unit,
  private val onSeek: (Duration) -> Unit,
  private val onEnd: () -> Unit,
) {
  private var isActive = false

  fun press(x: Float) {
    if (isActive) return
    isActive = true
    onStart()
    onSeek(timeAt(x))
  }

  fun drag(x: Float) {
    if (!isActive) return
    onSeek(timeAt(x))
  }

  fun release() {
    if (!isActive) return
    isActive = false
    onEnd()
  }

  private fun timeAt(x: Float): Duration = (scale.timeAt(scrollPx() + x) - sourceOffset()).coerceAtLeast(Duration.ZERO)
}

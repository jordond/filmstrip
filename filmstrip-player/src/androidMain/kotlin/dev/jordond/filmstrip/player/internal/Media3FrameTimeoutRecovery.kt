package dev.jordond.filmstrip.player.internal

import androidx.media3.common.PlaybackException
import dev.jordond.filmstrip.media3.internal.failure.timedOutProcessingFrames
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.TimeSource

internal class Media3FrameTimeoutRecovery(
  private val surfaceShown: () -> Boolean,
  private val reload: () -> Unit,
  private val time: TimeSource.WithComparableMarks = TimeSource.Monotonic,
  private val window: Duration = FRAME_TIMEOUT_WINDOW,
) {
  private var last: ComparableTimeMark? = null

  var awaitingSurface: Boolean = false
    private set

  fun absorbs(error: PlaybackException): Boolean {
    if (!error.timedOutProcessingFrames()) return false
    val previous = last
    if (previous != null && previous.elapsedNow() < window) return false
    last = time.markNow()
    if (surfaceShown()) reload() else awaitingSurface = true
    return true
  }

  fun resume() {
    if (!awaitingSurface) return
    awaitingSurface = false
    reload()
  }

  fun reloaded() {
    awaitingSurface = false
  }
}

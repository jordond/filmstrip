package dev.jordond.filmstrip.player.internal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal class Media3PausedFrame(
  private val scope: CoroutineScope,
  private val renderedUs: () -> Long,
  private val isEnded: () -> Boolean,
  private val isPlayWanted: () -> Boolean,
  private val landingOf: (Duration) -> Duration,
  private val firstSlotOf: (Duration) -> Duration,
  private val replayed: () -> Duration?,
  private val duration: () -> Duration,
  private val playhead: () -> Duration,
  private val emitPosition: (Duration) -> Unit,
) {
  fun drawn(): Duration? {
    val landing = renderedUs().takeIf { it != NO_FRAME }?.let { landingOf(it.microseconds) } ?: return null
    val replay = replayed() ?: return landing
    return if (firstSlotOf(replay) == landing) replay else landing
  }

  fun resting(): Duration? = if (isPlayWanted()) null else drawn()

  fun position(): Duration {
    val length = duration()
    return if (isEnded()) length else playhead().let { if (length > Duration.ZERO) minOf(it, length) else it }
  }

  fun onEnded() {
    emitPosition(position())
  }

  fun onFrame() {
    scope.launch { if (!isPlayWanted()) emitPosition(position()) }
  }

  fun onClockRead() {
    if (!isPlayWanted()) emitPosition(position())
  }

  fun onPaused() {
    scope.launch { emitPosition(position()) }
  }
}

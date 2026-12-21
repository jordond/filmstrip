package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Composition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration

internal class HeldRedraw(
  private val scope: CoroutineScope,
  private val redraw: () -> Unit,
) {
  private var job: Job? = null
  private var running: Duration? = null

  fun sync(interval: Duration?) {
    if (interval == running && (interval == null || job?.isActive == true)) return
    job?.cancel()
    running = interval
    job =
      interval?.let { every ->
        scope.launch {
          while (true) {
            delay(every)
            redraw()
          }
        }
      }
  }
}

/**
 * Whether any effect that draws in this edit asks a preview to keep drawing a held frame.
 *
 * A paused engine redraws on a timer while this is true, so an effect that moves on its own keeps moving.
 *
 * @return True when at least one drawn effect asks for redraws while held.
 */
@InternalFilmstripApi
public fun Composition.redrawsWhileHeld(): Boolean =
  (effects + tracks.flatMap { track -> track.effects + track.clips.flatMap { it.effects } })
    .any { it.redrawsWhileHeld && !it.isInert }

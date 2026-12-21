package dev.jordond.filmstrip.player.internal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

internal class BrowserPlaybackLoops(
  private val scope: CoroutineScope,
  private val isPlaying: () -> Boolean,
  private val onTick: suspend () -> Unit,
  private val onFrame: suspend () -> Boolean,
) {
  private var transport: Job? = null
  private var pump: Job? = null
  private var pumpHandle: Int? = null

  fun start() {
    transport =
      scope.launch {
        while (isActive && isPlaying()) {
          delay(TRANSPORT_TICK)
          onTick()
        }
      }
    pumpFrames()
  }

  fun stop() {
    transport?.cancel()
    transport = null
    pumpHandle?.let { cancelAnimationFrame(it) }
    pumpHandle = null
    pump?.cancel()
    pump = null
  }

  private fun pumpFrames() {
    pumpHandle =
      requestAnimationFrame {
        pumpHandle = null
        pump =
          scope.launch {
            if (isPlaying() && onFrame()) pumpFrames()
          }
      }
  }

  private companion object {
    val TRANSPORT_TICK = 16.milliseconds
  }
}

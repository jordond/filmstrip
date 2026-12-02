package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.player.SeekAccuracy
import kotlin.time.Duration

internal fun interface PlatformSeek {
  fun seek(
    position: Duration,
    accuracy: SeekAccuracy,
    wrap: Boolean,
    onComplete: (landed: Duration) -> Unit,
  )
}

internal enum class SeekResolution {
  Landed,

  Superseded,
}

internal class SeekChase(
  private val platformSeek: PlatformSeek,
  private val isReady: () -> Boolean,
  private val onResolved: (position: Duration, resolution: SeekResolution) -> Unit,
) {
  private var chaseTime: SeekRequest? = null
  private var inFlight: SeekRequest? = null

  val isSeeking: Boolean get() = isSeekInProgress || chaseTime != null

  private val isSeekInProgress: Boolean get() = inFlight != null

  fun request(
    position: Duration,
    accuracy: SeekAccuracy,
    wrap: Boolean = false,
  ) {
    val superseded = chaseTime
    chaseTime = SeekRequest(position, accuracy, wrap)
    superseded?.let { onResolved(it.position, SeekResolution.Superseded) }
    trySeekToChaseTime()
  }

  fun onReady() {
    trySeekToChaseTime()
  }

  fun release() {
    val outstanding = listOfNotNull(inFlight, chaseTime)
    inFlight = null
    chaseTime = null
    outstanding.forEach { onResolved(it.position, SeekResolution.Superseded) }
  }

  private fun trySeekToChaseTime() {
    if (isSeekInProgress) return
    val request = chaseTime ?: return
    if (!isReady()) return

    chaseTime = null
    inFlight = request
    platformSeek.seek(request.position, request.accuracy, request.wrap) { landed ->
      if (inFlight === request) {
        inFlight = null
        onResolved(landed, SeekResolution.Landed)
        trySeekToChaseTime()
      }
    }
  }
}

private class SeekRequest(
  val position: Duration,
  val accuracy: SeekAccuracy,
  val wrap: Boolean,
)

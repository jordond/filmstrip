package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.player.SeekAccuracy
import kotlin.time.Duration

internal class FakePlatformSeek : PlatformSeek {
  val issued: MutableList<IssuedSeek> = mutableListOf()

  var isReady: Boolean = true

  override fun seek(
    position: Duration,
    accuracy: SeekAccuracy,
    wrap: Boolean,
    onComplete: (landed: Duration) -> Unit,
  ) {
    issued += IssuedSeek(position, accuracy, wrap, onComplete)
  }

  fun drain(landing: (Duration) -> Duration = { it }) {
    var next = issued.firstOrNull { !it.isComplete }
    while (next != null) {
      next.complete(landed = landing(next.position))
      next = issued.firstOrNull { !it.isComplete }
    }
  }
}

internal class IssuedSeek(
  val position: Duration,
  val accuracy: SeekAccuracy,
  val wrap: Boolean,
  private val onComplete: (landed: Duration) -> Unit,
) {
  var isComplete: Boolean = false
    private set

  fun complete(landed: Duration = position) {
    isComplete = true
    onComplete(landed)
  }

  fun completeAgain(landed: Duration = position) {
    onComplete(landed)
  }
}

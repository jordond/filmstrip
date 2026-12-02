package dev.jordond.filmstrip.player.internal

import platform.AVFoundation.AVPlayer
import platform.Foundation.NSLock

internal fun engineFor(player: AVPlayer): AvPlayerEngine? = enginesLock.guarded { engines[player] }

private val engines = mutableMapOf<AVPlayer, AvPlayerEngine>()

private val enginesLock = NSLock()

internal fun registerEngine(
  player: AVPlayer,
  engine: AvPlayerEngine?,
) {
  enginesLock.guarded { if (engine == null) engines.remove(player) else engines[player] = engine }
}

private inline fun <T> NSLock.guarded(block: () -> T): T {
  lock()
  try {
    return block()
  } finally {
    unlock()
  }
}

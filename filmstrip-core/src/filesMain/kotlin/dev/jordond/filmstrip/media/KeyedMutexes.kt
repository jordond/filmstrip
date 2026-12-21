package dev.jordond.filmstrip.media

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class KeyedMutexes {
  private class Held {
    val mutex = Mutex()
    var users = 0
  }

  private val guard = MediaBytesLock()
  private val held = HashMap<String, Held>()

  val size: Int get() = guarded { held.size }

  suspend fun <T> withLock(
    key: String,
    block: suspend () -> T,
  ): T {
    val entry = guarded { held.getOrPut(key, ::Held).also { it.users++ } }
    try {
      return entry.mutex.withLock { block() }
    } finally {
      guarded { if (--entry.users == 0) held.remove(key) }
    }
  }

  private inline fun <T> guarded(block: () -> T): T {
    guard.lock()
    try {
      return block()
    } finally {
      guard.unlock()
    }
  }
}

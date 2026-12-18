package dev.jordond.filmstrip.player.internal.thumbnail

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

internal class SharedLowering<K : Any, V : Any>(
  private val scope: CoroutineScope,
  private val keeps: (V) -> Boolean,
) {
  private val lock = Any()
  private var latest: Flight<K, V>? = null

  suspend fun of(
    key: K,
    lower: suspend () -> V,
  ): V {
    val flight = synchronized(lock) { joined(key, lower) }
    try {
      return flight.result.await()
    } finally {
      synchronized(lock) { leave(flight) }
    }
  }

  private fun joined(
    key: K,
    lower: suspend () -> V,
  ): Flight<K, V> {
    val flight =
      latest?.takeIf { it.key == key } ?: Flight<K, V>(key).also { fresh ->
        fresh.result =
          scope.async(start = CoroutineStart.LAZY) {
            var kept = false
            try {
              lower().also { kept = keeps(it) }
            } finally {
              if (!kept) forget(fresh)
            }
          }
        latest = fresh
        fresh.result.start()
      }
    flight.waiters++
    return flight
  }

  private fun leave(flight: Flight<K, V>) {
    flight.waiters--
    if (flight.waiters == 0 && !flight.result.isCompleted) {
      flight.result.cancel()
      if (latest === flight) latest = null
    }
  }

  private fun forget(flight: Flight<K, V>) {
    synchronized(lock) { if (latest === flight) latest = null }
  }

  private class Flight<K, V>(
    val key: K,
  ) {
    lateinit var result: Deferred<V>
    var waiters = 0
  }
}

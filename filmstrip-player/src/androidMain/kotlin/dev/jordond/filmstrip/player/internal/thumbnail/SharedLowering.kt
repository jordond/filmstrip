package dev.jordond.filmstrip.player.internal.thumbnail

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

internal class SharedLowering<K : Any, V : Any>(
  private val scope: CoroutineScope,
  private val deadline: Duration,
  private val idleKept: Int,
  private val late: () -> V,
  private val keeps: (V) -> Boolean,
) {
  private val lock = Any()
  private val flights = mutableMapOf<K, Flight<V>>()
  private val idle = ArrayDeque<K>()

  suspend fun <R> using(
    key: K,
    lower: suspend () -> V,
    use: suspend (V) -> R,
  ): R {
    val flight = synchronized(lock) { joined(key, lower) }
    try {
      return use(flight.result.await())
    } finally {
      synchronized(lock) { left(key, flight) }
    }
  }

  private fun joined(
    key: K,
    lower: suspend () -> V,
  ): Flight<V> {
    val flight =
      flights[key] ?: Flight<V>().also { fresh ->
        fresh.result =
          scope.async(start = CoroutineStart.LAZY) {
            var kept = false
            try {
              withTimeoutOrNull(deadline) { lower() }?.also { kept = keeps(it) } ?: late()
            } finally {
              if (!kept) synchronized(lock) { forget(key, fresh) }
            }
          }
        flights[key] = fresh
        fresh.result.start()
      }
    idle.remove(key)
    flight.users++
    return flight
  }

  private fun left(
    key: K,
    flight: Flight<V>,
  ) {
    flight.users--
    if (flight.users > 0) return
    if (!flight.result.isCompleted) {
      flight.result.cancel()
      forget(key, flight)
      return
    }
    if (flights[key] !== flight) return
    idle.addLast(key)
    while (idle.size > idleKept) flights.remove(idle.removeFirst())
  }

  private fun forget(
    key: K,
    flight: Flight<V>,
  ) {
    if (flights[key] !== flight) return
    flights.remove(key)
    idle.remove(key)
  }

  private class Flight<V> {
    lateinit var result: Deferred<V>
    var users = 0
  }
}

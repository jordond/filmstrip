package dev.jordond.filmstrip.player.internal.thumbnail

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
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
      return use(flight.answer.await())
    } finally {
      synchronized(lock) { left(key, flight) }
    }
  }

  private fun joined(
    key: K,
    lower: suspend () -> V,
  ): Flight<V> {
    val flight = flights[key] ?: started(key, lower)
    idle.remove(key)
    flight.users++
    return flight
  }

  private fun started(
    key: K,
    lower: suspend () -> V,
  ): Flight<V> {
    val flight = Flight<V>()
    flight.work =
      scope.launch(start = CoroutineStart.LAZY) {
        var kept = false
        try {
          val value = lower()
          kept = flight.answer.complete(value) && keeps(value)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (
          @Suppress("TooGenericExceptionCaught") broken: Throwable,
        ) {
          flight.answer.completeExceptionally(broken)
        } finally {
          flight.timer.cancel()
          if (!kept) synchronized(lock) { forget(key, flight) }
        }
      }
    flight.timer =
      scope.launch(start = CoroutineStart.LAZY) {
        delay(deadline)
        if (flight.answer.complete(late())) {
          synchronized(lock) { forget(key, flight) }
          flight.work.cancel()
        }
      }
    flights[key] = flight
    flight.work.start()
    flight.timer.start()
    return flight
  }

  private fun left(
    key: K,
    flight: Flight<V>,
  ) {
    flight.users--
    if (flight.users > 0) return
    if (!flight.answer.isCompleted) {
      flight.work.cancel()
      flight.timer.cancel()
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
    val answer = CompletableDeferred<V>()
    lateinit var work: Job
    lateinit var timer: Job
    var users = 0
  }
}

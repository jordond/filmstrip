package dev.jordond.filmstrip.player.internal.thumbnail

import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

class SharedLoweringThreadsTest {
  @Test
  fun `threads asking for one key together wait for one lowering`() {
    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    val lowerings = SharedLowering<String, Any>(scope, 10.seconds, 1, late = { Any() }) { true }
    val lowered = AtomicInteger()
    val start = CountDownLatch(1)
    val answers = arrayOfNulls<Any>(THREADS)

    val threads =
      List(THREADS) { index ->
        thread {
          start.await()
          answers[index] =
            runBlocking {
              lowerings.using(KEY, lower = {
                Thread.sleep(LOWER_MILLIS)
                lowered.incrementAndGet()
                Any()
              }) { it }
            }
        }
      }
    start.countDown()
    threads.forEach { it.join() }
    scope.cancel()

    lowered.get() shouldBe 1
    answers.toSet().size shouldBe 1
  }

  @Test
  fun `a lowering blocking its thread past the deadline answers late on time`() {
    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    val lowerings = SharedLowering<String, String>(scope, BLOCKED_DEADLINE, 1, late = { LATE }) { true }
    val released = CountDownLatch(1)
    val lowered = AtomicInteger()

    val started = System.nanoTime()
    val answers =
      runBlocking {
        List(CALLERS) {
          async {
            lowerings.using(KEY, lower = {
              lowered.incrementAndGet()
              released.await()
              BLOCKED
            }) { it }
          }
        }.awaitAll()
      }
    val waited = (System.nanoTime() - started).nanoseconds
    val again = runBlocking { lowerings.using(KEY, lower = { lowered.incrementAndGet().toString() }) { it } }
    released.countDown()
    scope.cancel()

    answers shouldBe List(CALLERS) { LATE }
    waited shouldBeLessThan BLOCKED_DEADLINE * 10
    again shouldBe "2"
  }

  private companion object {
    const val CALLERS = 4
    const val LATE = "late"
    const val BLOCKED = "blocked"
    val BLOCKED_DEADLINE = 200.milliseconds
    const val THREADS = 8
    const val LOWER_MILLIS = 50L
    const val KEY = "composition"
  }
}

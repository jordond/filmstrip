package dev.jordond.filmstrip.player.internal.thumbnail

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class SharedLoweringThreadsTest {
  @Test
  fun `threads asking for one key together wait for one lowering`() {
    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    val lowerings = SharedLowering<String, Any>(scope, 10.seconds, 1) { true }
    val lowered = AtomicInteger()
    val start = CountDownLatch(1)
    val answers = arrayOfNulls<Any>(THREADS)

    val threads =
      List(THREADS) { index ->
        thread {
          start.await()
          answers[index] =
            runBlocking {
              lowerings.using(KEY, late = { Any() }, lower = {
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

  private companion object {
    const val THREADS = 8
    const val LOWER_MILLIS = 50L
    const val KEY = "composition"
  }
}

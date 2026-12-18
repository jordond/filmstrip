package dev.jordond.filmstrip.player.internal.thumbnail

import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SerialReadbacksTest {
  private val main = StandardTestDispatcher()

  @BeforeTest
  fun takeTheMainDispatcher() {
    Dispatchers.setMain(main)
  }

  @AfterTest
  fun restoreTheMainDispatcher() {
    Dispatchers.resetMain()
  }

  @Test
  fun `readbacks lower one at a time off the thread that asks`() {
    val readbacks = SerialReadbacks()
    val running = AtomicInteger()
    val most = AtomicInteger()
    val asking = Thread.currentThread()

    val threads =
      runBlocking {
        List(CALLERS) {
          async {
            readbacks.run {
              most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
              Thread.sleep(LOWER_MILLIS)
              running.decrementAndGet()
              Thread.currentThread()
            }
          }
        }.awaitAll()
      }

    most.get() shouldBe 1
    threads shouldNotContain asking
  }

  @Test
  fun `a readback asked for on the main dispatcher is lowered off it`() {
    val readbacks = SerialReadbacks()
    var lowered: Thread? = null

    val asking = Thread.currentThread()

    runTest(main) { readbacks.run { lowered = Thread.currentThread() } }

    lowered shouldNotBe asking
    lowered?.name?.startsWith(DEFAULT_WORKER) shouldBe true
  }

  private companion object {
    const val CALLERS = 6
    const val LOWER_MILLIS = 20L
    const val DEFAULT_WORKER = "DefaultDispatcher-worker"
  }
}

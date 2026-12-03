package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionRequest
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainOnly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class EngineThreadTest {
  private val engineThread = Executors.newSingleThreadExecutor { Thread(it, ENGINE_THREAD) }
  private val dispatcher = engineThread.asCoroutineDispatcher()

  @AfterTest
  fun shutDown() {
    dispatcher.close()
  }

  @Test
  fun everyTransportCallReachesTheEngineOnItsOwnThread() {
    val seen = Collections.synchronizedList(mutableListOf<String>())
    val engine = FakePlayerEngine(dispatcher) { seen += Thread.currentThread().name }
    val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())

    val callers =
      listOf("caller-a", "caller-b").map { name ->
        thread(name = name) {
          player.play()
          player.seekTo(1.seconds, SeekAccuracy.Exact)
          player.setComposition(SetCompositionRequest(SECOND)) { }
        }
      }
    callers.forEach { it.join() }
    drain()

    seen shouldContainOnly listOf(ENGINE_THREAD)
    engine.calls.count { it == "play" } shouldBe 2
    engine.seeks.size shouldBe 2
    engine.requests.size shouldBe 3
  }

  @Test
  fun positionListenersAddedAndCancelledFromManyThreadsLeaveNoneBehind() {
    val engine = FakePlayerEngine(dispatcher)
    val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
    val heard = CopyOnWriteArrayList<Int>()
    val escaped = CopyOnWriteArrayList<Throwable>()
    val start = CountDownLatch(1)
    drain()

    val callers =
      (0 until CALLERS).map { index ->
        thread(name = "caller-$index") {
          start.await()
          try {
            repeat(PAIRS) {
              player.addPositionListener(1.milliseconds) { heard += index }.cancel()
            }
          } catch (failure: Throwable) {
            escaped += failure
          }
        }
      }
    val pusher =
      thread(name = "pusher") {
        start.await()
        repeat(PAIRS) { tick ->
          runBlocking(dispatcher) { engine.push { onPosition(tick.milliseconds) } }
        }
      }
    start.countDown()
    callers.forEach { it.join() }
    pusher.join()
    drain()
    heard.clear()

    runBlocking(dispatcher) { engine.push { onPosition(PAIRS.seconds) } }
    drain()

    escaped.shouldBeEmpty()
    heard.shouldBeEmpty()
  }

  private fun drain() {
    engineThread.submit { }.get(5, TimeUnit.SECONDS)
  }

  private companion object {
    const val ENGINE_THREAD = "engine"
    const val CALLERS = 4
    const val PAIRS = 1000

    val FIRST = compositionOf { clip(MediaSource.ofPath("/fixtures/first.mp4")) }
    val SECOND = compositionOf { clip(MediaSource.ofPath("/fixtures/second.mp4")) }
  }
}

package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.player.internal.AudioOutput
import dev.jordond.filmstrip.player.internal.EngineAudio
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test

class EngineAudioTest {
  private val opens = AtomicInteger()
  private val release = CountDownLatch(1)
  private val started = CompletableDeferred<Unit>()
  private val sink = FakeSink()
  private val refusals = mutableListOf<String>()

  private val audio =
    EngineAudio(
      AudioOutput(
        opens = { true },
        open = {
          opens.incrementAndGet()
          started.complete(Unit)
          release.await()
          sink
        },
      ),
    ) { refusals += it }

  @Test
  fun `a pump cancelled while the line opens still keeps the line`() =
    runBlocking<Unit> {
      val pump = async { audio.sink() }
      started.await()
      pump.cancel()
      yield()
      release.countDown()

      audio.sink() shouldBe sink
      opens.get() shouldBe 1
      refusals shouldBe emptyList()
    }

  @Test
  fun `a release racing the open closes the line it opened`() =
    runBlocking<Unit> {
      val pump = async { audio.sink() }
      started.await()
      val closing = async(kotlinx.coroutines.Dispatchers.IO) { audio.close() }
      release.countDown()
      pump.await()
      closing.await()

      sink.closed shouldBe true
    }
}

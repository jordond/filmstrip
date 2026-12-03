package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test

class EngineDispatchTest {
  @Test
  fun aCallMadeOnTheEnginesDispatcherHasReachedItBeforeReturning() {
    val dispatcher = OwnedDispatcher()
    val engine = FakePlayerEngine(dispatcher)
    val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
    dispatcher.runQueued()

    dispatcher.owned = true
    player.play()

    engine.calls shouldBe listOf("play")
  }

  @Test
  fun aCallMadeElsewhereWaitsForTheEnginesDispatcherInCallOrder() {
    val dispatcher = OwnedDispatcher()
    val engine = FakePlayerEngine(dispatcher)
    val player = EngineVideoPlayer(engine, FIRST, ComponentRegistry.Builder().build())
    dispatcher.runQueued()

    player.play()
    player.pause()

    engine.calls.shouldBeEmpty()
    dispatcher.runQueued()
    engine.calls shouldBe listOf("play", "pause")
  }

  private class OwnedDispatcher : CoroutineDispatcher() {
    var owned = false
    private val queue = ArrayDeque<Runnable>()

    override fun isDispatchNeeded(context: CoroutineContext): Boolean = !owned

    override fun dispatch(
      context: CoroutineContext,
      block: Runnable,
    ) {
      queue.addLast(block)
    }

    fun runQueued() {
      while (queue.isNotEmpty()) queue.removeFirst().run()
    }
  }

  private companion object {
    val FIRST = compositionOf { clip(MediaSource.ofPath("/fixtures/first.mp4")) }
  }
}

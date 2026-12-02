package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeMonotonicallyIncreasing
import io.kotest.matchers.collections.shouldHaveAtLeastSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AndroidShuttleMediaTest {
  @Test
  fun aSeekCompletesOnceItsFrameIsOnTheSurface() =
    onSurface { surface ->
      for (second in SEEK_SECONDS) {
        val before = surface.picture()
        surface.seekAndAwait(second.seconds)
        val atCompletion = surface.pictureAfter(before, COMPOSITOR_LAG)
        delay(SETTLE)
        val settled = surface.picture()

        withClue("the seek to ${second}s completed before the surface moved off the frame it was on") {
          atCompletion shouldNotBe before
        }
        withClue("the seek to ${second}s completed on a frame the surface did not stay on") {
          atCompletion shouldBe settled
        }
      }
    }

  @Test
  fun aSeekToTheFrameShowingCompletesAfterAPause() =
    onSurface { surface ->
      repeat(RESTING_SEEKS) {
        surface.player.play()
        delay(PLAY_SPELL)
        surface.player.pause()
        surface.seekAndAwait(surface.player.currentPosition())
        surface.seekAndAwait(surface.player.currentPosition())
      }
    }

  @Test
  fun aShuttleLandsEveryFrameExactlyOnTheOutputGrid() =
    onSurface { surface ->
      val positions = CopyOnWriteArrayList<Duration>()
      val listener = surface.player.addPositionListener(TICK) { positions += it }
      surface.seekAndAwait(Duration.ZERO)
      positions.clear()

      surface.player.beginShuttle(FAST)
      awaitOrFail("the shuttle to reach the end") {
        surface.events.any { it is PlaybackEvent.ShuttleReachedEdge && it.edge == ShuttleEdge.End }
      }
      surface.player.endShuttle()
      listener.cancel()

      val shown = positions.distinct()
      shown shouldHaveAtLeastSize MIN_SHUTTLE_FRAMES
      shown.shouldBeMonotonicallyIncreasing()
      val grid = (0..LAST_SLOT).map { outputSlotTime(it.toLong(), FrameRate.of(RATE)).inWholeMilliseconds.milliseconds }
      withClue("a shuttle frame landed between two slots") {
        shown.filter { it !in grid } shouldBe emptyList()
      }
      shown.last() shouldBe grid.last()
    }

  private fun onSurface(body: suspend (ShuttleSurface) -> Unit) =
    runTest(timeout = TIMEOUT) {
      withContext(Dispatchers.Default) { withShuttleSurface(body = body) }
    }

  private companion object {
    val TIMEOUT: Duration = 3.minutes
    val SETTLE: Duration = 500.milliseconds

    val COMPOSITOR_LAG: Duration = if (runsOnEmulator) 250.milliseconds else Duration.ZERO
    val PLAY_SPELL: Duration = 150.milliseconds
    val TICK: Duration = 1.milliseconds
    const val RATE = LONG_CLIP_RATE
    val SEEK_SECONDS = listOf(3, 9, 1, 6, 11, 4, 8, 2)

    const val FAST = 7f
    const val RESTING_SEEKS = 12
    const val MIN_SHUTTLE_FRAMES = 5
    val LAST_SLOT: Int = (LONG_CLIP_LENGTH.inWholeSeconds * LONG_CLIP_RATE).toInt() - 1
  }
}

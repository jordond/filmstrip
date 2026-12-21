package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.player.contract.contractTest
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.toList
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

class AppleThumbnailRunMediaTest {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `a run comes back whole and in the order it was asked for`() =
    contractTest {
      val filmstrip = Filmstrip { playerBackend() }
      val composition = appleFixtureComposition()

      val started = TimeSource.Monotonic.markNow()
      val received = filmstrip.frames(composition, RUN_POSITIONS, STRIP_HEIGHT).toList()
      println("a run of ${received.size} tiles filled in ${started.elapsedNow().inWholeMilliseconds}ms")

      try {
        received.size shouldBe RUN_POSITIONS.size

        val frames = received.map { it as? FrameResult.Success ?: fail(it) }
        frames.forEach { it.image.heightPx shouldBe STRIP_HEIGHT }

        val times = frames.map { it.presentationTime }
        withClue("the run came back out of order: $times") {
          times.zipWithNext().all { (earlier, later) -> earlier <= later }.shouldBeTrue()
        }
      } finally {
        received.forEach { (it as? FrameResult.Success)?.image?.close() }
      }
    }

  private fun fail(result: FrameResult): Nothing =
    kotlin.test.fail("a tile of the run failed: ${(result as FrameResult.Failure).error.message}")

  private companion object {
    const val STRIP_HEIGHT = 120

    val RUN_POSITIONS: List<Duration> =
      listOf(100, 300, 500, 700, 900, 1100, 1300, 1400).map { it.milliseconds }
  }
}

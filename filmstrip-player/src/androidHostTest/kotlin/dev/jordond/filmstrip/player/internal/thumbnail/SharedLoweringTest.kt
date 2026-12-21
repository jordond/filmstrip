package dev.jordond.filmstrip.player.internal.thumbnail

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SharedLoweringTest {
  private var lowered = 0
  private var stopped = 0

  @Test
  fun `callers asking for one key at once share one lowering`() =
    runTest {
      val lowerings = sharedIn()
      val gate = CompletableDeferred<Unit>()

      val first = async { lowerings.of(KEY) { gated(gate) } }
      val second = async { lowerings.of(KEY) { gated(gate) } }
      runCurrent()
      gate.complete(Unit)

      first.await() shouldBe LOWERED
      second.await() shouldBe LOWERED
      lowered shouldBe 1
    }

  @Test
  fun `two keys in flight at once each lower once`() =
    runTest {
      val lowerings = sharedIn()
      val gate = CompletableDeferred<Unit>()

      val strip = async { lowerings.of(KEY) { gated(gate) } }
      val frame = async { lowerings.of(OTHER) { gated(gate) } }
      val stripAgain = async { lowerings.of(KEY) { gated(gate) } }
      runCurrent()
      gate.complete(Unit)
      listOf(strip, frame, stripAgain).forEach { it.await() }

      lowered shouldBe 2
    }

  @Test
  fun `a later caller reuses the lowering it keeps`() =
    runTest {
      val lowerings = sharedIn()

      lowerings.of(KEY) { counted(LOWERED) }
      lowerings.of(KEY) { counted(LOWERED) } shouldBe LOWERED

      lowered shouldBe 1
    }

  @Test
  fun `a lowering it does not keep is lowered again`() =
    runTest {
      val lowerings = sharedIn()

      lowerings.of(KEY) { counted(REFUSED) }
      lowerings.of(KEY) { counted(REFUSED) }

      lowered shouldBe 2
    }

  @Test
  fun `a lowering that throws reaches every caller and the next caller lowers again`() =
    runTest {
      val lowerings = sharedIn()
      val gate = CompletableDeferred<Unit>()

      val first = async { runCatching { lowerings.of(KEY) { broken(gate) } } }
      val second = async { runCatching { lowerings.of(KEY) { broken(gate) } } }
      runCurrent()
      gate.complete(Unit)

      first.await().exceptionOrNull()?.message shouldBe BROKEN
      second.await().exceptionOrNull()?.message shouldBe BROKEN
      lowerings.of(KEY) { counted(LOWERED) } shouldBe LOWERED
      lowered shouldBe 2
    }

  @Test
  fun `only the most recent idle lowerings stay kept`() =
    runTest {
      val lowerings = sharedIn()

      lowerings.of(KEY) { counted(LOWERED) }
      lowerings.of(OTHER) { counted(LOWERED) }
      lowerings.of(THIRD) { counted(LOWERED) }
      lowerings.of(OTHER) { counted(LOWERED) }
      lowerings.of(KEY) { counted(LOWERED) }

      lowered shouldBe 4
    }

  @Test
  fun `a lowering every caller has left is stopped`() =
    runTest {
      val lowerings = sharedIn()

      val first = async { lowerings.of(KEY) { held() } }
      val second = async { lowerings.of(KEY) { held() } }
      runCurrent()
      first.cancel()
      runCurrent()
      stopped shouldBe 0

      second.cancel()
      runCurrent()

      stopped shouldBe 1
      lowered shouldBe 1
    }

  @Test
  fun `a caller after a stopped lowering starts a fresh one`() =
    runTest {
      val lowerings = sharedIn()

      val left = async { lowerings.of(KEY) { held() } }
      runCurrent()
      left.cancel()
      runCurrent()

      lowerings.of(KEY) { counted(LOWERED) } shouldBe LOWERED
      lowered shouldBe 2
    }

  @Test
  fun `a lowering past its deadline gives every caller the late answer and the next caller lowers again`() =
    runTest {
      val lowerings = sharedIn()

      val first = async { lowerings.of(KEY) { held() } }
      advanceTimeBy(DEADLINE / 2)
      val second = async { lowerings.of(KEY) { held() } }
      advanceTimeBy(DEADLINE / 2 + 1.seconds)
      runCurrent()

      first.await() shouldBe LATE
      second.await() shouldBe LATE
      stopped shouldBe 1
      lowerings.of(KEY) { counted(LOWERED) } shouldBe LOWERED
      lowered shouldBe 2
    }

  @Test
  fun `a lowering stays held while a caller uses it`() =
    runTest {
      val lowerings = sharedIn()
      val done = CompletableDeferred<Unit>()

      val using =
        async {
          lowerings.using(KEY, lower = { counted(LOWERED) }) { done.await() }
        }
      runCurrent()
      lowerings.of(OTHER) { counted(LOWERED) }
      lowerings.of(THIRD) { counted(LOWERED) }
      lowerings.of(KEY) { counted(LOWERED) }
      done.complete(Unit)
      using.await()

      lowered shouldBe 3
    }

  private fun TestScope.sharedIn(): SharedLowering<String, String> =
    SharedLowering(
      backgroundScope + SupervisorJob(backgroundScope.coroutineContext[Job]),
      DEADLINE,
      IDLE_KEPT,
      late = { LATE },
    ) { it != REFUSED }

  private suspend fun SharedLowering<String, String>.of(
    key: String,
    lower: suspend () -> String,
  ): String = using(key, lower = lower) { it }

  private suspend fun gated(gate: CompletableDeferred<Unit>): String {
    lowered++
    gate.await()
    return LOWERED
  }

  private suspend fun broken(gate: CompletableDeferred<Unit>): String {
    lowered++
    gate.await()
    throw IllegalStateException(BROKEN)
  }

  private fun counted(answer: String): String {
    lowered++
    return answer
  }

  private suspend fun held(): String {
    lowered++
    try {
      awaitCancellation()
    } finally {
      stopped++
    }
  }

  private companion object {
    const val KEY = "composition"
    const val OTHER = "another composition"
    const val THIRD = "a third composition"
    const val LOWERED = "lowered"
    const val REFUSED = "refused"
    const val LATE = "late"
    const val BROKEN = "broken"
    const val IDLE_KEPT = 2
    val DEADLINE = 10.seconds
  }
}

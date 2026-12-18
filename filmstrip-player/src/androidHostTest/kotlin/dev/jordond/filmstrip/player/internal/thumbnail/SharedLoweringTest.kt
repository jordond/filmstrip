package dev.jordond.filmstrip.player.internal.thumbnail

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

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
  fun `a new key lets go of the last lowering`() =
    runTest {
      val lowerings = sharedIn()

      lowerings.of(KEY) { counted(LOWERED) }
      lowerings.of(OTHER) { counted(LOWERED) }
      lowerings.of(KEY) { counted(LOWERED) }

      lowered shouldBe 3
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

  private fun TestScope.sharedIn(): SharedLowering<String, String> = SharedLowering(backgroundScope) { it != REFUSED }

  private suspend fun gated(gate: CompletableDeferred<Unit>): String {
    lowered++
    gate.await()
    return LOWERED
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
    const val LOWERED = "lowered"
    const val REFUSED = "refused"
  }
}

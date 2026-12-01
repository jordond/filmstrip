package dev.jordond.filmstrip.export

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaOutput
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class ExportFlowsTest {
  @Test
  fun `returns the success an export ends on`() =
    runTest {
      flowOf(ExportStatus.Started, HALF, SUCCESS).awaitFinished() shouldBeSameInstanceAs SUCCESS
    }

  @Test
  fun `returns the failure an export ends on`() =
    runTest {
      flowOf(ExportStatus.Started, HALF, FAILURE).awaitFinished() shouldBeSameInstanceAs FAILURE
    }

  @Test
  fun `hands every progress on in the order it came`() =
    runTest {
      val seen = mutableListOf<ExportStatus.Progress>()

      flowOf(ExportStatus.Started, QUARTER, HALF, ExportStatus.Adjusted(emptyList()), SUCCESS)
        .awaitFinished { seen += it }

      seen shouldBe listOf(QUARTER, HALF)
    }

  @Test
  fun `cancelling the caller cancels the export`() =
    runTest {
      val cancelled = CompletableDeferred<Boolean>()
      val export =
        flow {
          emit(ExportStatus.Started)
          try {
            awaitCancellation()
          } finally {
            cancelled.complete(true)
          }
        }

      val caller = launch { export.awaitFinished() }
      runCurrent()
      caller.cancelAndJoin()

      cancelled.await() shouldBe true
    }

  private companion object {
    val QUARTER = ExportStatus.Progress(0.25f, 1.seconds, null)
    val HALF = ExportStatus.Progress(0.5f, 2.seconds, null)
    val SUCCESS =
      ExportStatus.Success(MediaOutput.File("out.mp4"), MediaInfo(4.seconds, null, emptyList(), true), emptyList())
    val FAILURE = ExportStatus.Failure(FilmstripError.Underlying(null, "The encoder stopped."))
  }
}

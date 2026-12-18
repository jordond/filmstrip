package dev.jordond.filmstrip.player.internal.thumbnail

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.media3.internal.preview.Media3ReadbackPlan
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.runs
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
class Media3ThumbnailSourceFailureTest {
  private val planner = mockk<Media3ThumbnailPlanner>()
  private val request = ThumbnailRequest(Composition(tracks = emptyList()), Duration.ZERO, 90, 1L, precise = false)

  @BeforeTest
  fun stubTheReaderThread() {
    mockkConstructor(HandlerThread::class, Handler::class)
    every { anyConstructed<HandlerThread>().start() } just runs
    every { anyConstructed<HandlerThread>().looper } returns mockk(relaxed = true)
    every { anyConstructed<HandlerThread>().quitSafely() } returns true
  }

  @AfterTest
  fun releaseTheStubs() {
    unmockkAll()
  }

  @Test
  fun `a lowering past its deadline reaches the callback as timed out`() =
    runTest {
      lowersTo(PlanResult.Refused(LOWERING_TIMED_OUT))

      failureOf() shouldBe LOWERING_TIMED_OUT
    }

  @Test
  fun `a readback lowering that refuses hands on its own error`() =
    runTest {
      val refusal = FilmstripError.Underlying(null, REFUSED)
      lowersTo(PlanResult.Ready(plan()))
      coEvery { planner.readbacksAt(any(), any(), any()) } throws Media3LoweringFailure(refusal)

      failureOf() shouldBe refusal
    }

  @Test
  fun `a readback lowering that breaks fails the request instead of the app`() =
    runTest {
      lowersTo(PlanResult.Ready(plan()))
      coEvery { planner.readbacksAt(any(), any(), any()) } throws IllegalStateException(BROKEN)

      failureOf().shouldBeInstanceOf<FilmstripError.Underlying>().message shouldContain BROKEN
    }

  private fun lowersTo(result: PlanResult<Media3ReadbackPlan, FilmstripError>) {
    coEvery { planner.lowered<Any?>(any(), any()) } coAnswers {
      secondArg<suspend (PlanResult<Media3ReadbackPlan, FilmstripError>) -> Any?>().invoke(result)
    }
  }

  private fun plan(): Media3ReadbackPlan = Media3ReadbackPlan(mockk(), mockk<Media3ClipReads>(), mockk())

  private fun TestScope.failureOf(): FilmstripError {
    val escaped = mutableListOf<Throwable>()
    val scope =
      CoroutineScope(
        StandardTestDispatcher(testScheduler) + SupervisorJob() + CoroutineExceptionHandler { _, it -> escaped += it },
      )
    var answer: FrameResult? = null
    Media3ThumbnailSource(scope, mockk<Context>(relaxed = true), planner).requestThumbnail(request) { answer = it }
    advanceUntilIdle()
    scope.cancel()

    escaped shouldBe emptyList()
    return answer.shouldBeInstanceOf<FrameResult.Failure>().error
  }

  private companion object {
    const val REFUSED = "refused"
    const val BROKEN = "broken"
  }
}

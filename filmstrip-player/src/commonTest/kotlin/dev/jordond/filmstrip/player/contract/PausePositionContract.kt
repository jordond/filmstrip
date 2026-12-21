package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.PlayerFeature
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.internal.seekLandingOf
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestResult
import kotlin.time.Duration

internal class PausePositionContract(
  private val createEngine: (CoroutineScope) -> EngineUnderTest,
  private val fixture: Composition,
  private val rate: FrameRate,
) {
  fun reportsASteadySlotAndTheOneOnScreenWhereTheBackendKnowsIt(): TestResult =
    pausedTest { subject, recorder, duration ->
      for (point in POINTS) {
        val at = duration * point
        recorder.pauseAfter(subject, at)
        val reported = recorder.playhead ?: Duration.ZERO

        settle()
        withClue("The playhead read $reported after a pause past $at, and then ${recorder.playhead}.") {
          recorder.playhead shouldBe reported
          val read = subject.engine.readback.awaitFrame(reported)
          outputSlotOf(read.presentationTime, rate) shouldBe outputSlotOf(reported, rate)
          val shown = subject.shownAt()
          withClue("Whether the backend named the picture it shows, which it said it does or does not") {
            (shown != null) shouldBe subject.namesPictureShown
          }
          if (shown != null) outputSlotOf(reported, rate) shouldBe outputSlotOf(shown, rate)
        }
      }
    }

  fun aStepFromThePauseLandsOnTheNeighbours(): TestResult =
    pausedTest { subject, recorder, duration ->
      if (!subject.engine.features.supports(PlayerFeature.FrameStepping)) return@pausedTest
      recorder.pauseAfter(subject, duration / 2)
      val shown = outputSlotOf(recorder.playhead ?: Duration.ZERO, rate)

      for ((step, slot) in listOf(1 to shown + 1, -1 to shown, -1 to shown - 1)) {
        subject.engine.stepFrames(step)
        awaitContract("the step of $step to land on slot $slot") {
          recorder.playhead == outputSlotTime(slot, rate)
        }
      }
    }

  fun aPlayAfterAPauseNeverReadsBehindIt(): TestResult =
    pausedTest { subject, recorder, duration ->
      recorder.pauseAfter(subject, duration / 3)
      val shown = seekLandingOf(recorder.playhead ?: Duration.ZERO, duration, rate)
      val from = recorder.playheads.size

      subject.engine.play()
      val past = shown + outputSlotTime(1, rate)
      awaitContract("the playhead to move on from $shown") { (recorder.playhead ?: Duration.ZERO) >= past }
      subject.engine.pause()
      subject.quiet()

      recorder.playheads.drop(from).forEach { seekLandingOf(it, duration, rate) shouldBeGreaterThanOrEqualTo shown }
    }

  private suspend fun ContractRecorder.pauseAfter(
    subject: EngineUnderTest,
    at: Duration,
  ) {
    subject.engine.seekTo(Duration.ZERO, SeekAccuracy.Exact)
    awaitContract("the seek back to the start") { playhead == Duration.ZERO }
    subject.quiet()
    subject.engine.play()
    awaitContract("the playhead to pass $at") { (playhead ?: Duration.ZERO) >= at }
    subject.engine.pause()
    subject.quiet()
  }

  private suspend fun EngineUnderTest.quiet() {
    awaitStep("the engine to go quiet") { awaitQuiet() }
  }

  private fun pausedTest(body: suspend (EngineUnderTest, ContractRecorder, Duration) -> Unit): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val duration = recorder.lastState.duration ?: error("The engine reported no duration to pause within.")
        body(subject, recorder, duration)
      }
    }

  private companion object {
    val POINTS = listOf(0.25, 0.5, 0.75)
  }
}

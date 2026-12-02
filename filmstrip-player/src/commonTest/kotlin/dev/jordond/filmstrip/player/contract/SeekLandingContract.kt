package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionResult
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestResult
import kotlin.time.Duration

internal class SeekLandingContract(
  private val createEngine: (CoroutineScope) -> EngineUnderTest,
  private val fixture: Composition,
  private val rate: FrameRate,
) {
  fun everySeekCompletesOnce(): TestResult =
    seekTest { subject, recorder, duration ->
      for (burst in BURST_SIZES) {
        val before = recorder.seekCompletions.size
        spreadOver(duration, burst).forEach { subject.engine.seekTo(it, SeekAccuracy.Exact) }

        awaitContract("$burst seeks to complete") { recorder.seekCompletions.size - before >= burst }
        awaitContract("the seeking axis to settle after $burst seeks") { !recorder.lastState.isSeeking }
        subject.quiet()

        recorder.seekCompletions.size - before shouldBe burst
      }
    }

  fun anExactSeekReportsItsSlot(
    roundsDownAt: Double,
    roundsUpAt: Double,
  ): TestResult =
    seekTest { subject, recorder, duration ->
      val positions =
        listOf(offGrid(duration, roundsDownAt, rate, thirds = 1), offGrid(duration, roundsUpAt, rate, thirds = -1))
      for (at in positions) {
        val landing = outputSlotTime(outputSlotOf(at, rate), rate)
        val before = recorder.seekCompletions.size
        subject.engine.seekTo(at, SeekAccuracy.Exact)
        awaitContract("the seek to $at to complete") { recorder.seekCompletions.size > before }

        recorder.seekCompletions.last().position shouldBe landing
        recorder.playhead shouldBe landing

        subject.quiet()
        recorder.playhead shouldBe landing
      }
    }

  fun aRelaxedSeekReportsItsSlot(
    at: Double,
    tolerance: Duration,
  ): TestResult =
    seekTest { subject, recorder, duration ->
      val target = offGrid(duration, at, rate, thirds = 1)
      val earliest = outputSlotTime(outputSlotOf((target - tolerance).coerceAtLeast(Duration.ZERO), rate), rate)
      val latest = outputSlotTime(outputSlotOf(target + tolerance, rate), rate)
      val before = recorder.seekCompletions.size
      subject.engine.seekTo(target, SeekAccuracy.Nearest)
      awaitContract("the relaxed seek to $target to complete") { recorder.seekCompletions.size > before }

      val reported = recorder.seekCompletions.last().position
      outputSlotTime(outputSlotOf(reported, rate), rate) shouldBe reported
      reported shouldBeGreaterThanOrEqualTo earliest
      reported shouldBeLessThanOrEqualTo latest

      subject.quiet()
      recorder.playhead shouldBe reported
    }

  private suspend fun EngineUnderTest.quiet() {
    awaitStep("the engine to go quiet") { awaitQuiet() }
  }

  private fun seekTest(body: suspend (EngineUnderTest, ContractRecorder, Duration) -> Unit): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val duration = recorder.lastState.duration ?: error("The engine reported no duration to seek within.")
        body(subject, recorder, duration)
      }
    }

  private companion object {
    val BURST_SIZES = listOf(1, 2, 5, 9)

    fun spreadOver(
      duration: Duration,
      count: Int,
    ): List<Duration> = (1..count).map { step -> duration * (step / (count + 1.0)) }
  }
}

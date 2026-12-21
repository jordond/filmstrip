package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionResult
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestResult
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal class ReadbackSlotContract(
  private val createEngine: (CoroutineScope) -> EngineUnderTest,
  private val fixture: Composition,
  private val rate: FrameRate,
) {
  fun aFrameReadAtAPositionIsOfItsSlot(): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val duration = recorder.lastState.duration ?: error("The engine reported no duration to read within.")

        for (point in POINTS) {
          val slot = outputSlotOf(duration * point, rate)
          for (at in positionsIn(slot)) {
            val before = recorder.seekCompletions.size
            subject.engine.seekTo(at, SeekAccuracy.Exact)
            awaitContract("the seek to $at to complete") { recorder.seekCompletions.size > before }

            val read = subject.engine.readback.awaitFrame(at)
            withClue("A frame read at $at was stamped ${read.presentationTime}") {
              outputSlotOf(read.presentationTime, rate) shouldBe outputSlotOf(at, rate)
            }
          }
        }
      }
    }

  private fun positionsIn(slot: Long): List<Duration> {
    val start = outputSlotTime(slot, rate)
    val half = firstMicrosecondOf(slot + 1)
    check(outputSlotOf(half - 1.microseconds, rate) == slot) { "The microsecond before $half is not in slot $slot." }
    return listOf(start, start + (half - start) / 2, half - 1.microseconds, half)
  }

  private fun firstMicrosecondOf(slot: Long): Duration =
    ((2 * slot - 1) * rate.denominator * MICROS_PER_SECOND + 2L * rate.numerator - 1)
      .div(
        2L * rate.numerator,
      ).microseconds

  private companion object {
    val POINTS = listOf(0.25, 0.5, 0.75)
    const val MICROS_PER_SECOND = 1_000_000L
  }
}

package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.internal.seekLandingOf
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeIn
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestResult
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class RelaxedSeekContract(
  private val createEngine: (CoroutineScope) -> EngineUnderTest,
  private val fixture: Composition,
  private val rate: FrameRate,
) {
  fun holdsThenStaysWhereItLanded(offGridAt: Double): TestResult =
    eachTarget(offGridAt, playing = false) { _, readings, landed ->
      readings.forEach { it shouldBe landed }
    }

  fun holdsThenPlaysOnFromWhereItLanded(offGridAt: Double): TestResult =
    eachTarget(offGridAt, playing = true) { duration, readings, landed ->
      val slots = readings.map { seekLandingOf(it, duration, rate) }
      slots.forEach { it shouldBeGreaterThanOrEqualTo landed }
      slots.zipWithNext().forEach { (earlier, later) -> later shouldBeGreaterThanOrEqualTo earlier }
    }

  private fun eachTarget(
    offGridAt: Double,
    playing: Boolean,
    afterLanding: (duration: Duration, readings: List<Duration>, landed: Duration) -> Unit,
  ): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val duration = recorder.lastState.duration ?: fail("The engine reported no duration to seek within.")

        for (at in TARGETS + offGrid(duration, offGridAt, rate, thirds = 1)) {
          val parked = recorder.seekCompletions.size
          subject.engine.seekTo(Duration.ZERO, SeekAccuracy.Exact)
          awaitContract("the seek back to the start to complete") { recorder.seekCompletions.size > parked }
          awaitStep("the engine to go quiet") { subject.awaitQuiet() }

          val requested = seekLandingOf(at, duration, rate)
          val from = recorder.playheads.size
          val seeks = recorder.seekCompletions.size
          subject.engine.seekTo(at, SeekAccuracy.Nearest)
          if (playing) subject.engine.play()
          awaitContract("the relaxed seek to $at to complete") { recorder.seekCompletions.size > seeks }
          if (playing) subject.engine.pause()
          awaitStep("the engine to go quiet") { subject.awaitQuiet() }

          val completed =
            recorder.events
              .withIndex()
              .filter { it.value is PlaybackEvent.SeekCompleted }[seeks]
              .index
          val landed = recorder.seekCompletions[seeks].position
          val atCompletion = recorder.playheadsAtEvents[completed]
          val held = recorder.playheads.subList(from, atCompletion)
          val after = recorder.playheads.drop(atCompletion)
          withClue("Readings $held then $after for the seek to $at, asking for $requested and landing on $landed.") {
            held.shouldNotBeEmpty()
            held.forEach { it shouldBeIn listOf(requested, landed) }
            held.last() shouldBe landed
            held.dropWhile { it == requested }.forEach { it shouldBe landed }
            afterLanding(duration, after, landed)
          }
        }
      }
    }

  private companion object {
    val TARGETS: List<Duration> = listOf(700.milliseconds, 1050.milliseconds)
  }
}

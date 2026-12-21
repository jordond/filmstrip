package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.internal.heldPosition
import dev.jordond.filmstrip.player.internal.seekLandingOf
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestResult
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

internal class RebuildContract(
  private val createEngine: (CoroutineScope) -> EngineUnderTest,
  private val fixture: Composition,
  private val rate: FrameRate,
) {
  fun keepsPlaying(): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) { recorder ->
        val duration = subject.engine.loadSeekable(recorder, fixture)

        val from = offGrid(duration, PLAY_FROM, rate, thirds = 0)
        subject.engine.seekAndWait(recorder, from)
        subject.engine.play()
        awaitContract("playback to move the playhead") { recorder.playheads.last() > from }

        val before = recorder.playheads.size
        val mark = recorder.mark()
        val since = TimeSource.Monotonic.markNow()
        val eventsMark = recorder.events.size
        subject.engine.awaitComposition(fixture.cutInTwo(rate)).shouldBeInstanceOf<SetCompositionResult.Success>()
        recorder.lastState.playWhenReady shouldBe true
        val boundary = recorder.playheadsBeforeRebuild(mark)
        awaitContract("the playhead to advance after the rebuild") {
          val rebuilt = recorder.playheads.drop(boundary)
          rebuilt.size >= 2 && rebuilt.last() > rebuilt.first()
        }

        recorder.lastState.playWhenReady shouldBe true
        val playing = recorder.playheads.size
        subject.engine.pause()
        awaitContract("the play axis to settle after pausing") { !recorder.lastState.playWhenReady }
        subject.quiet()

        val elapsed = since.elapsedNow()
        recorder.events.drop(eventsMark).filterIsInstance<PlaybackEvent.Ended>() shouldBe emptyList()
        val left = recorder.playheads.subList(before - 1, boundary)
        val rebuilt = recorder.playheads.drop(boundary)
        left.shouldNotStepBack()
        if (subject.pauseLandsOnSlot) {
          rebuilt.take(playing - boundary).shouldNotStepBack()
          rebuilt.last() shouldBeGreaterThanOrEqualTo rebuilt[playing - boundary - 1] - outputSlotTime(1, rate)
        } else {
          rebuilt.shouldNotStepBack()
        }
        rebuilt.first().inWholeMicroseconds shouldBeGreaterThanOrEqualTo left.last().inWholeMicroseconds
        rebuilt.first() shouldBeGreaterThanOrEqualTo heldPosition(left.last(), duration, rate, null, playing = true)
        rebuilt.last() shouldBeLessThanOrEqualTo left.first() + elapsed + READING_SLACK
      }
    }

  fun staysPaused(): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) { recorder ->
        val duration = subject.engine.loadSeekable(recorder, fixture)

        val middle = offGrid(duration, HOLD_AT, rate, thirds = 0)
        subject.engine.seekAndWait(recorder, middle)
        subject.quiet()

        val mark = recorder.mark()
        val playheads = recorder.playheads.size
        val rebuilt = subject.engine.awaitComposition(fixture.cutInTwo(rate))
        rebuilt.shouldBeInstanceOf<SetCompositionResult.Success>().duration shouldBe duration
        awaitContract("the rebuild to finish") { recorder.lastState.status == PlaybackStatus.Ready }
        subject.quiet()

        recorder.statesSince(mark).forEach { it.playWhenReady shouldBe false }
        recorder.reportedSince(playheads) shouldBe heldPosition(middle, duration, rate, null, playing = false)
      }
    }

  fun pausedLandsOnLastFrame(loop: Boolean): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) { recorder ->
        val duration = subject.engine.loadSeekable(recorder, fixture)

        val range = if (loop) TimeRange.from(offGrid(duration, LOOP_HELD_FROM, rate, thirds = 0)) else null
        range?.let(subject.engine::setLoopRange)
        val at = offGrid(duration, SHORTEN_FROM, rate, thirds = 0)
        subject.engine.seekAndWait(recorder, at)
        subject.quiet()

        val playheads = recorder.playheads.size
        val shorter = outputSlotTime(outputSlotOf(duration / 2, rate), rate)
        val rebuilt = subject.engine.awaitComposition(fixture.shortenedTo(shorter))
        val loaded = rebuilt.shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the rebuild to finish") { recorder.lastState.status == PlaybackStatus.Ready }
        subject.quiet()

        recorder.lastState.playWhenReady shouldBe false
        recorder.reportedSince(playheads) shouldBe heldPosition(at, loaded.duration, rate, range, playing = false)
      }
    }

  fun playingWrapsIntoLoopRange(): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) { recorder ->
        val duration = subject.engine.loadSeekable(recorder, fixture)

        val range = TimeRange.from(offGrid(duration, LOOP_HELD_FROM, rate, thirds = 0))
        subject.engine.setLoopRange(range)
        val at = offGrid(duration, SHORTEN_FROM, rate, thirds = 0)
        subject.engine.seekAndWait(recorder, at)
        subject.engine.play()
        awaitContract("playback to move the playhead") { recorder.playheads.last() > at }

        val before = recorder.playheads.size
        val shorter = outputSlotTime(outputSlotOf(duration / 2, rate), rate)
        val rebuilt = subject.engine.awaitComposition(fixture.shortenedTo(shorter))
        val loaded = rebuilt.shouldBeInstanceOf<SetCompositionResult.Success>()
        val wrapped = heldPosition(at, loaded.duration, rate, range, playing = true)
        recorder.lastState.playWhenReady shouldBe true
        awaitContract("the playhead to advance from the wrap") { recorder.playheads.last() > wrapped }

        recorder.lastState.playWhenReady shouldBe true
        subject.engine.pause()
        awaitContract("the play axis to settle after pausing") { !recorder.lastState.playWhenReady }
        subject.quiet()

        val readings = recorder.playheads.drop(before)
        val landing = readings.indexOfFirst { it < at }
        landing shouldBeGreaterThanOrEqualTo 0
        readings.drop(landing).forEach { it shouldBeGreaterThanOrEqualTo wrapped }
      }
    }

  fun pausedStaysPastLoopRange(next: Composition): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) { recorder ->
        val duration = subject.engine.loadSeekable(recorder, fixture)

        val range =
          TimeRange.of(offGrid(duration, RANGE_FROM, rate, thirds = 0), offGrid(duration, RANGE_TO, rate, thirds = 0))
        subject.engine.setLoopRange(range)
        val past = offGrid(duration, PAST_RANGE_AT, rate, thirds = 0)
        subject.engine.seekAndWait(recorder, past)
        subject.quiet()
        val landed = seekLandingOf(past, duration, rate)

        val mark = recorder.mark()
        subject.engine.awaitComposition(next).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the edit to finish") { recorder.lastState.status == PlaybackStatus.Ready }
        subject.quiet()

        recorder.statesSince(mark).forEach { it.playWhenReady shouldBe false }
        recorder.playhead shouldBe landed
      }
    }

  fun plainClipEditHoldsTheTransport(
    plain: Composition,
    edited: Composition,
    prepares: suspend () -> Boolean,
  ): TestResult =
    pausedParameterEdit(plain, edited) { recorder, mark, _ ->
      recorder.statesSince(mark).any { it.status == PlaybackStatus.Preparing } shouldBe prepares()
    }

  fun frameMovingEditHoldsTheTransport(
    moved: Composition,
    reportsFrame: Boolean,
  ): TestResult =
    pausedParameterEdit(fixture, moved) { recorder, _, before ->
      if (reportsFrame) recorder.previewInfo.last().outputSize shouldNotBe before
    }

  private fun pausedParameterEdit(
    from: Composition,
    to: Composition,
    check: suspend (recorder: ContractRecorder, mark: ContractMark, frameBefore: Size) -> Unit,
  ): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) { recorder ->
        val duration = subject.engine.loadSeekable(recorder, from)

        val middle = offGrid(duration, HOLD_AT, rate, thirds = 0)
        subject.engine.seekAndWait(recorder, middle)
        subject.quiet()

        val frameBefore = recorder.previewInfo.last().outputSize
        val mark = recorder.mark()
        val loaded = subject.engine.awaitComposition(to)
        loaded.shouldBeInstanceOf<SetCompositionResult.Success>().duration shouldBe duration
        awaitContract("the edit to finish") { recorder.lastState.status == PlaybackStatus.Ready }
        subject.quiet()

        recorder.statesSince(mark).forEach { it.playWhenReady shouldBe false }
        recorder.playhead shouldBe heldPosition(middle, duration, rate, null, playing = false)
        check(recorder, mark, frameBefore)
      }
    }

  private fun List<Duration>.shouldNotStepBack() {
    zipWithNext { earlier, later -> later shouldBeGreaterThanOrEqualTo earlier }
  }

  private suspend fun EngineUnderTest.quiet() {
    awaitStep("the engine to go quiet") { awaitQuiet() }
  }

  private companion object {
    const val PLAY_FROM = 0.1
    const val HOLD_AT = 0.5
    const val SHORTEN_FROM = 0.8
    const val LOOP_HELD_FROM = 0.2

    const val RANGE_FROM = 0.3
    const val RANGE_TO = 0.5
    const val PAST_RANGE_AT = 0.7

    val READING_SLACK = 250.milliseconds
  }
}

internal fun offGrid(
  duration: Duration,
  fraction: Double,
  rate: FrameRate,
  thirds: Int,
): Duration {
  val slot = outputSlotOf(duration * fraction, rate)
  val last = outputSlotOf(duration, rate) - 1
  check(slot in 1 until last) { "Slot $slot is not strictly inside $duration at $rate fps." }
  return outputSlotTime(slot, rate) + (rate.period / 3) * thirds
}

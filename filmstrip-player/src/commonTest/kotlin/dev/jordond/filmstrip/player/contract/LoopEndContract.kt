package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.internal.loopWrapOf
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestResult
import kotlin.test.fail
import kotlin.time.Duration

internal class LoopEndContract(
  private val createEngine: (CoroutineScope) -> EngineUnderTest,
  private val fixture: Composition,
  private val rate: FrameRate,
) {
  fun wrapsAtTheCompositionEnd(
    thirds: Int,
    shape: (start: Duration, duration: Duration) -> TimeRange,
  ): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val duration = recorder.lastState.duration ?: fail("The engine reported no duration to loop within.")

        val range = shape(offGrid(duration, LOOP_FROM, rate, thirds), duration)
        val wrap = loopWrapOf(range, duration, rate) ?: fail("The loop range at ${range.start} has nothing to loop.")
        val firstSlot = outputSlotTime(wrap.firstSlot, rate)
        subject.engine.setLoopRange(range)

        val approach = outputSlotTime(outputSlotOf(duration * APPROACH_AT, rate), rate)
        val seeks = recorder.seekCompletions.size
        subject.engine.seekTo(approach, SeekAccuracy.Exact)
        awaitContract("the seek to $approach to complete") { recorder.seekCompletions.size > seeks }

        val eventsMark = recorder.events.size
        val positionsMark = (recorder.playheads.size - 1).coerceAtLeast(0)
        subject.engine.play()
        awaitLoopWraps(recorder, eventsMark, positionsMark, count = 2)

        recorder.lastState.playWhenReady shouldBe true
        recorder.lastState.status shouldNotBe PlaybackStatus.Ended
        subject.engine.pause()
        awaitContract("the play axis to settle after pausing") { !recorder.lastState.playWhenReady }
        awaitStep("the engine to go quiet") { subject.awaitQuiet() }

        val since = recorder.events.drop(eventsMark)
        since.filterIsInstance<PlaybackEvent.Ended>() shouldBe emptyList()
        val looped = since.filterIsInstance<PlaybackEvent.RangeLooped>()
        looped.forEach { it.range shouldBe range }

        val positions = recorder.playheads.drop(positionsMark)
        val drops = dropIndices(positions)
        drops.map { index -> positions[index] }.forEach { it shouldBe firstSlot }
        drops.size shouldBe looped.size
        positions.drop(drops.first()).forEach { it shouldBeGreaterThanOrEqualTo firstSlot }

        val events = recorder.events
        val marks = recorder.playheadsAtEvents
        val playheads = recorder.playheads
        val allDrops = dropIndices(playheads)
        val laps = (eventsMark until events.size).filter { events[it] is PlaybackEvent.RangeLooped }
        laps.forEachIndexed { number, lap ->
          playheads[marks[lap]] shouldBe firstSlot
          val landed =
            (lap + 1 until events.size).firstOrNull { events[it] is PlaybackEvent.SeekCompleted }
              ?: fail("The wrap's seek after lap ${number + 1} never completed.")
          playheads.subList(marks[lap], marks[landed]).forEach { it shouldBe firstSlot }
          val nextDrop = allDrops.firstOrNull { it >= marks[landed] }
          val playing = if (nextDrop == null) playheads.size else nextDrop - 1
          playheads.subList(marks[landed], playing.coerceAtLeast(marks[landed])).forEach { it shouldBeLessThan wrap.at }
        }
      }
    }

  fun endsAtTheDuration(): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val duration = recorder.lastState.duration ?: fail("The engine reported no duration to play to the end of.")

        val approach = outputSlotTime(outputSlotOf(duration * APPROACH_AT, rate), rate)
        val seeks = recorder.seekCompletions.size
        subject.engine.seekTo(approach, SeekAccuracy.Exact)
        awaitContract("the seek to $approach to complete") { recorder.seekCompletions.size > seeks }

        val eventsMark = recorder.events.size
        subject.engine.play()
        awaitContract("playback to reach the end") {
          recorder.events.drop(eventsMark).any { it is PlaybackEvent.Ended }
        }
        awaitStep("the engine to go quiet") { subject.awaitQuiet() }

        val ended =
          recorder.events
            .drop(eventsMark)
            .filterIsInstance<PlaybackEvent.Ended>()
            .single()
        ended.finalPosition shouldBe duration
        recorder.lastState.status shouldBe PlaybackStatus.Ended
        recorder.playhead shouldBe duration

        subject.engine.pause()
        awaitStep("the engine to go quiet after a pause at the end") { subject.awaitQuiet() }
        recorder.playhead shouldBe duration
      }
    }

  fun playsAgainAfterTheEnd(): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val duration = recorder.lastState.duration ?: fail("The engine reported no duration to play to the end of.")

        val approach = outputSlotTime(outputSlotOf(duration * APPROACH_AT, rate), rate)
        var seeks = recorder.seekCompletions.size
        subject.engine.seekTo(approach, SeekAccuracy.Exact)
        awaitContract("the seek to $approach to complete") { recorder.seekCompletions.size > seeks }
        val endMark = recorder.events.size
        subject.engine.play()
        awaitContract("playback to reach the end") {
          recorder.events.drop(endMark).any { it is PlaybackEvent.Ended }
        }
        awaitStep("the engine to go quiet at the end") { subject.awaitQuiet() }

        seeks = recorder.seekCompletions.size
        subject.engine.seekTo(Duration.ZERO, SeekAccuracy.Exact)
        awaitContract("the seek back to the start to complete") { recorder.seekCompletions.size > seeks }
        val replayMark = recorder.events.size
        val past = outputSlotTime(REPLAY_PAST_SLOTS, rate)
        subject.engine.play()
        awaitContract("playback to run past $past again") {
          recorder.lastState.isPlaying && (recorder.playhead ?: Duration.ZERO) > past
        }

        recorder.lastState.status shouldBe PlaybackStatus.Ready
        recorder.events
          .drop(replayMark)
          .filterIsInstance<PlaybackEvent.Ended>()
          .shouldBeEmpty()
        subject.engine.pause()
      }
    }

  private suspend fun awaitLoopWraps(
    recorder: ContractRecorder,
    eventsMark: Int,
    positionsMark: Int,
    count: Int,
  ) {
    awaitContract("playback to wrap $count times") {
      val since = recorder.events.drop(eventsMark)
      since.firstOrNull { it is PlaybackEvent.Ended }?.let { fail("Playback reported $it instead of wrapping.") }
      val looped = since.count { it is PlaybackEvent.RangeLooped }
      looped >= count &&
        dropIndices(recorder.playheads.drop(positionsMark)).size >= count &&
        recorder.playheads.size > lastLapMark(recorder, eventsMark)
    }
  }

  private fun lastLapMark(
    recorder: ContractRecorder,
    eventsMark: Int,
  ): Int {
    val events = recorder.events
    val lap = (eventsMark until events.size).last { events[it] is PlaybackEvent.RangeLooped }
    return recorder.playheadsAtEvents[lap]
  }

  private companion object {
    const val LOOP_FROM = 0.7
    const val APPROACH_AT = 0.9
    const val REPLAY_PAST_SLOTS = 3L

    fun dropIndices(readings: List<Duration>): List<Int> =
      (1 until readings.size).filter { index -> readings[index] < readings[index - 1] }
  }
}

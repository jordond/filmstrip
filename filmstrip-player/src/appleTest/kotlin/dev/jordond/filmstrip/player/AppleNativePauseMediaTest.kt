package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.contract.ContractRecorder
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.AvPlayerEngine
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestResult
import platform.AVFoundation.AVPlayerTimeControlStatusPaused
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.pause
import platform.AVFoundation.timeControlStatus
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * What a pause made on the native player does to playback the AVFoundation engine started.
 *
 * The engine stops with the player. It reports the change as one made outside filmstrip and where playback stopped,
 * plays no further laps of a loop range, and plays on from there when asked to.
 */
@OptIn(ExperimentalForeignApi::class)
class AppleNativePauseMediaTest {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `a native pause stops playback the engine started and is reported`(): TestResult = stopsWithThePlayer(null)

  @Test
  fun `a native pause inside a loop range plays no further lap`(): TestResult =
    stopsWithThePlayer(
      TimeRange.of(
        outputSlotTime(LOOP_FIRST_SLOT, FrameRate.of(FIXTURE_FRAME_RATE)),
        outputSlotTime(LOOP_END_SLOT, FrameRate.of(FIXTURE_FRAME_RATE)),
      ),
    )

  private fun stopsWithThePlayer(range: TimeRange?): TestResult =
    contractTest { scope ->
      val under = AppleEngineUnderTest(scope) { _, _ -> }
      val engine = under.engine
      withEngine(engine) { recorder ->
        load(engine, recorder)
        if (range != null) {
          val seeks = recorder.seekCompletions.size
          engine.seekTo(range.start, SeekAccuracy.Exact)
          awaitContract("the seek into the loop range to land") { recorder.seekCompletions.size > seeks }
          engine.setLoopRange(range)
        }

        val eventsMark = recorder.events.size
        engine.play()
        awaitMoving(recorder, "playback to get going")
        engine.platformPlayer.pause()
        awaitContract("the play axis to follow the native pause") { !recorder.lastState.playWhenReady }
        under.awaitQuiet()
        engine.drainCallbacks()

        engine.platformPlayer.timeControlStatus shouldBe AVPlayerTimeControlStatusPaused
        val since = recorder.events.drop(eventsMark)
        since shouldContain PlaybackEvent.ExternalPlayWhenReadyChanged(false)
        since.filterIsInstance<PlaybackEvent.Ended>().shouldBeEmpty()
        val stoppedAt = recorder.playheads.last()
        val clock =
          engine.platformPlayer.currentItem
            ?.currentTime()
            ?.toDuration() ?: fail("the player holds no item")
        outputSlotOf(stoppedAt, FrameRate.of(FIXTURE_FRAME_RATE)) shouldBe
          outputSlotOf(clock, FrameRate.of(FIXTURE_FRAME_RATE))

        val lapsMark = recorder.events.size
        val positionsMark = recorder.playheads.size
        delay(STILL_FOR)
        engine.drainCallbacks()
        recorder.playheads.drop(positionsMark).forEach { it shouldBe stoppedAt }
        recorder.events
          .drop(lapsMark)
          .filterIsInstance<PlaybackEvent.RangeLooped>()
          .shouldBeEmpty()

        engine.play()
        awaitContract("the play axis to follow the engine's play") { recorder.lastState.playWhenReady }
        awaitMoving(recorder, "playback to carry on")
        engine.pause()
        awaitContract("the play axis to settle after pausing") { !recorder.lastState.playWhenReady }
      }
    }

  private suspend fun load(
    engine: AvPlayerEngine,
    recorder: ContractRecorder,
  ) {
    engine.awaitComposition(appleFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
    awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
  }

  // Waits for the playhead to report MOVING_READINGS positions past where it stood, each later than the one before.
  private suspend fun awaitMoving(
    recorder: ContractRecorder,
    what: String,
  ) {
    val mark = recorder.playheads.size
    val from: Duration = recorder.playheads.lastOrNull() ?: Duration.ZERO
    awaitContract(what) {
      val readings = recorder.playheads.drop(mark)
      readings.size >= MOVING_READINGS && readings.last() > from
    }
    recorder.playheads.last() shouldBeGreaterThan from
  }

  private companion object {
    const val LOOP_FIRST_SLOT = 10L
    const val LOOP_END_SLOT = 28L
    const val MOVING_READINGS = 3

    // Long enough for a wrap tick still running to report a reading or a lap.
    val STILL_FOR: Duration = 300.milliseconds
  }
}

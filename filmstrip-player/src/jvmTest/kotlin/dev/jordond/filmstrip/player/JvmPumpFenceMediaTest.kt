package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitStep
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.FfmpegPlayerEngine
import dev.jordond.filmstrip.player.internal.loopWrapOf
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds

class JvmPumpFenceMediaTest {
  @Test
  fun `a paused seek lands before the engine goes quiet`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }

        for (position in PROBE_POSITIONS) {
          val before = recorder.seekCompletions.size
          subject.engine.seekTo(position, SeekAccuracy.Exact)
          recorder.seekCompletions.size shouldBe before

          awaitStep("the pump to park") { subject.engine.awaitQuiet() }
          recorder.seekCompletions.size shouldBe before + 1
        }
      }
    }

  @Test
  fun `a relaxed seek a landing hands over lands before the engine goes quiet`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }

        val before = recorder.seekCompletions.size
        subject.engine.seekTo(PROBE_POSITIONS.first(), SeekAccuracy.Exact)
        subject.engine.seekTo(PROBE_POSITIONS.last(), SeekAccuracy.Nearest)
        awaitStep("both pumps to park") { subject.engine.awaitQuiet() }

        val landing = outputSlotTime(KEY_SLOT, FIXTURE_RATE)
        recorder.seekCompletions.drop(before).map { it.position } shouldBe listOf(PROBE_POSITIONS.first(), landing)
        recorder.playhead shouldBe landing
      }
    }

  @Test
  fun `a wrap handed over while playing lands before the engine goes quiet`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)
      val range = TimeRange.from(LOOP_START)
      withEngine(subject.engine) { recorder ->
        subject.engine
          .awaitComposition(jvmFixtureComposition(), startAt = LOOP_START)
          .shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }
        val duration = recorder.lastState.duration ?: fail("the engine reported no duration")
        val wrap = loopWrapOf(range, duration, FIXTURE_RATE) ?: fail("$range has nothing to loop")

        subject.engine.setLoopRange(range)
        subject.engine.beginScrub()
        val before = recorder.seekCompletions.size
        subject.engine.play()
        awaitContract("playback to move on") { recorder.playhead?.let { it > LOOP_START } == true }
        coroutineScope {
          launch {
            awaitContract("$range to wrap") { recorder.events.any { it is PlaybackEvent.RangeLooped } }
            subject.engine.pause()
          }
          awaitStep("the wrap's pump to park") { subject.engine.awaitQuiet() }
        }

        recorder.seekCompletions.drop(before).map { it.position } shouldBe
          listOf(outputSlotTime(wrap.firstSlot, FIXTURE_RATE))
      }
    }

  private companion object {
    val LOOP_START = 1_000.milliseconds
    const val KEY_SLOT = 30L
  }
}

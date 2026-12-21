package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.player.FIXTURE_RATE
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerConfig
import dev.jordond.filmstrip.player.PlayerFeature
import dev.jordond.filmstrip.player.ScriptedPlanner
import dev.jordond.filmstrip.player.ScriptedStream
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitStep
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.jvmFixtureComposition
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

class FfmpegPlayerEngineShuttleTest {
  @Test
  fun `a shuttle presents one slot at a time and leaves no pump running`() =
    contractTest { scope ->
      val planner = ScriptedPlanner { ScriptedStream(it, FRAMES, status = 0) }
      val engine = FfmpegPlayerEngine(parent = scope, planner = planner, config = PlayerConfig(), audio = null)

      withEngine(engine) { recorder ->
        engine.features.supports(PlayerFeature.Shuttle) shouldBe true
        engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }
        val opened = planner.opened.size

        engine.beginShuttle(FAST)
        awaitContract("the shuttle to show a few frames") { planner.opened.size >= opened + SHOWN }
        engine.endShuttle()
        awaitStep("the engine to go quiet") { engine.awaitQuiet() }

        val shuttled = planner.opened.drop(opened)
        shuttled.forEach { it.closed shouldBe true }
        shuttled.map { it.startPosition }.forEach { it shouldBe slotAligned(it) }
        shuttled.map { it.startPosition } shouldBe shuttled.map { it.startPosition }.sorted()
      }
    }

  @Test
  fun `a stopped shuttle on a paused engine leaves its frame showing`() =
    contractTest { scope ->
      val planner = ScriptedPlanner { ScriptedStream(it, FRAMES, status = 0) }
      val engine = FfmpegPlayerEngine(parent = scope, planner = planner, config = PlayerConfig(), audio = null)

      withEngine(engine) { recorder ->
        engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }

        engine.beginShuttle(FAST)
        awaitContract("the shuttle to move the playhead") { recorder.playhead?.let { it > FIRST } == true }
        engine.endShuttle()
        awaitStep("the engine to go quiet") { engine.awaitQuiet() }
        val shown = recorder.playhead
        val opened = planner.opened.size
        awaitStep("the engine to go quiet again") { engine.awaitQuiet() }

        recorder.lastState.status shouldBe PlaybackStatus.Ready
        recorder.lastState.playWhenReady shouldBe false
        recorder.playhead shouldBe shown
        planner.opened.size shouldBe opened
      }
    }

  private fun slotAligned(at: kotlin.time.Duration) = outputSlotTime(outputSlotOf(at, FIXTURE_RATE), FIXTURE_RATE)

  private companion object {
    const val FRAMES = 4L
    const val FAST = 4f
    const val SHOWN = 3
    val FIRST = kotlin.time.Duration.ZERO
  }
}

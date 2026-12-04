package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.player.contract.ContractRecorder
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitStep
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.BrowserPlayerEngine
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.PreviewFrame
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration

class WebShuttleTest {
  @Test
  fun `a readback on the shuttle's playhead is handed the frame the shuttle drew`() =
    shuttleTest { engine, recorder, drawn ->
      engine.shuttleToTheEnd(recorder)
      val playhead = recorder.playhead ?: fail("The engine reported no playhead.")

      val read =
        engine.readback
          .frameAt(playhead)
          .shouldBeInstanceOf<ReadbackResult.Success>()
          .frame

      withClue("the frame read back at $playhead, with frames drawn at ${drawn.frames.keys}") {
        drawn.frames.keys shouldContain playhead
        read.presentationTime shouldBe playhead
        read.pixels shouldBeSameInstanceAs drawn.frames.getValue(playhead).pixels
      }
    }

  @Test
  fun `a readback away from the shuttle's playhead is drawn for it`() =
    shuttleTest { engine, recorder, drawn ->
      engine.shuttleToTheEnd(recorder)
      val playhead = recorder.playhead ?: fail("The engine reported no playhead.")
      val earlier = drawn.frames.keys.first { it != playhead }

      val read =
        engine.readback
          .frameAt(earlier)
          .shouldBeInstanceOf<ReadbackResult.Success>()
          .frame

      read.presentationTime shouldBe earlier
      read.pixels shouldNotBeSameInstanceAs drawn.frames.getValue(earlier).pixels
    }

  @Test
  fun `a readback after the shuttle ended is drawn again`() =
    shuttleTest { engine, recorder, drawn ->
      engine.shuttleToTheEnd(recorder)
      engine.endShuttle()
      awaitStep("the engine to go quiet") { engine.awaitQuiet() }
      val playhead = recorder.playhead ?: fail("The engine reported no playhead.")

      val read =
        engine.readback
          .frameAt(playhead)
          .shouldBeInstanceOf<ReadbackResult.Success>()
          .frame

      read.presentationTime shouldBe playhead
      drawn.frames[playhead]?.let { read.pixels shouldNotBeSameInstanceAs it.pixels }
    }

  @Test
  fun `a shuttle frame that fails in filmstrip code fails playback with its detail`() =
    contractTest { scope ->
      val engine = WebEngineUnderTest(scope, drawShuttleFrame = { _, _ -> error(DRAW_FAILED) }).engine
      withEngine(engine) { recorder ->
        engine.awaitComposition(webFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }

        engine.beginShuttle(RATE)
        awaitContract("the engine to report the failed draw") { recorder.events.any { it is PlaybackEvent.Failed } }

        val failed = recorder.events.filterIsInstance<PlaybackEvent.Failed>().first()
        failed.error.message shouldContain DRAW_FAILED
      }
    }

  @Test
  fun `a shuttle frame the browser fails to draw is skipped without failing playback`() =
    contractTest { scope ->
      val engine =
        WebEngineUnderTest(
          scope,
          drawShuttleFrame = { _, _ ->
            throwJsTypeError()
            null
          },
        ).engine
      withEngine(engine) { recorder ->
        engine.awaitComposition(webFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }

        engine.shuttleToTheEnd(recorder)

        recorder.events.filterIsInstance<PlaybackEvent.Failed>().shouldBeEmpty()
      }
    }

  private suspend fun BrowserPlayerEngine.shuttleToTheEnd(recorder: ContractRecorder) {
    beginShuttle(RATE)
    awaitContract("the shuttle to reach the end") {
      recorder.events.any { it is PlaybackEvent.ShuttleReachedEdge && it.edge == ShuttleEdge.End }
    }
    awaitStep("the engine to go quiet") { awaitQuiet() }
  }

  private fun shuttleTest(
    body: suspend (engine: BrowserPlayerEngine, recorder: ContractRecorder, drawn: DrawnFrames) -> Unit,
  ) = contractTest { scope ->
    val drawn = DrawnFrames()
    val engine = WebEngineUnderTest(scope, drawShuttleFrame = drawn::draw).engine
    withEngine(engine) { recorder ->
      engine.awaitComposition(webFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
      body(engine, recorder, drawn)
    }
  }

  private class DrawnFrames {
    val frames = mutableMapOf<Duration, PreviewFrame>()

    suspend fun draw(
      preview: BrowserPreview,
      at: Duration,
    ): PreviewFrame? = preview.frameAt(at)?.also { frames[it.presentationTime] = it }
  }

  private companion object {
    const val RATE = 2f
    const val DRAW_FAILED = "the shuttle draw failed"
  }
}

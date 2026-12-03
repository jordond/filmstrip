package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.ContractRecorder
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.AvPlayerEngine
import dev.jordond.filmstrip.player.internal.frameStepLanding
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.TestResult
import platform.darwin.dispatch_get_main_queue
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration

@OptIn(ExperimentalForeignApi::class)
class AppleSeekAbandonMediaTest {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `a refused load leaves the loaded item's seek counted until it lands`(): TestResult =
    withSeekHeld { engine, _, mainQueue ->
      engine.awaitComposition(unreadableComposition()).shouldBeInstanceOf<SetCompositionResult.Failure>()
      engine.fence.unansweredSeeks shouldBe 1

      mainQueue.open()
      engine.drainCallbacks()
      engine.fence.unansweredSeeks shouldBe 0
    }

  @Test
  fun `a new item abandons the seek its predecessor was holding`(): TestResult =
    withSeekHeld { engine, recorder, mainQueue ->
      val loads = engine.platformLoads
      val shorter = shorterComposition()
      engine.awaitComposition(shorter, startAt = Duration.ZERO).shouldBeInstanceOf<SetCompositionResult.Success>()
      engine.platformLoads shouldBe loads + 1
      engine.fence.unansweredSeeks shouldBe 0

      mainQueue.open()
      engine.drainCallbacks()
      engine.fence.unansweredSeeks shouldBe 0

      val landing = appleExportLowering(shorter).frameStepLanding(Duration.ZERO, 1) ?: fail("no next slot")
      awaitContract("the new item to be ready to seek") { recorder.lastState.status == PlaybackStatus.Ready }
      engine.stepFrames(1)
      awaitContract("the step to move the playhead") { recorder.playhead != Duration.ZERO }
      recorder.playhead shouldBe landing
    }

  private fun withSeekHeld(body: suspend (AvPlayerEngine, ContractRecorder, QueueGate) -> Unit): TestResult =
    contractTest { scope ->
      val engine = AppleEngineUnderTest(scope) { _, _ -> }.engine
      withEngine(engine) { recorder ->
        engine.awaitComposition(appleFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the item to be ready to seek") { recorder.lastState.status == PlaybackStatus.Ready }
        engine.drainCallbacks()

        val mainQueue = QueueGate()
        mainQueue.hold(dispatch_get_main_queue())
        try {
          engine.seekTo(PROBE_POSITIONS.first(), SeekAccuracy.Exact)
          engine.fence.unansweredSeeks shouldBe 1
          body(engine, recorder, mainQueue)
        } finally {
          mainQueue.open()
        }
      }
    }

  private fun unreadableComposition(): Composition =
    clipOf(MediaSource.ofPath(appleFixtureClip() + ".absent"), CLIP_LENGTH)

  private fun shorterComposition(): Composition = clipOf(MediaSource.ofPath(appleFixtureClip()), CLIP_LENGTH / 2)

  private fun clipOf(
    source: MediaSource,
    length: Duration,
  ): Composition = Composition(tracks = listOf(Track(listOf(Clip(source, TimeRange.of(Duration.ZERO, length))))))
}

package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.contract.EngineUnderTest
import dev.jordond.filmstrip.player.contract.FailingItem
import dev.jordond.filmstrip.player.contract.Interruption
import dev.jordond.filmstrip.player.contract.PlayerEngineContractTest
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.cutInTwo
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.AvPlayerEngine
import dev.jordond.filmstrip.player.internal.NEAREST_SEEK_TOLERANCE
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestResult
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonNewDeviceAvailable
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.AVFoundation.AVPlayerRateDidChangeReasonAppBackgrounded
import platform.AVFoundation.AVPlayerRateDidChangeReasonSetRateCalled
import kotlin.test.Test
import kotlin.time.Duration

class IosEngineContractMediaTest : PlayerEngineContractTest() {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  @IgnoreOnSimulator
  override fun aSurfaceReadingAPausedPlayerGetsTheFirstFrameThenAParameterEdit() =
    super.aSurfaceReadingAPausedPlayerGetsTheFirstFrameThenAParameterEdit()

  @Test
  @IgnoreOnSimulator
  override fun aPlayingShuttleEndsPlayingFromTheFrameShowing() = super.aPlayingShuttleEndsPlayingFromTheFrameShowing()

  @Test
  @IgnoreOnSimulator
  override fun aFrameReadBackAtAPositionIsOfTheSlotItNames() = super.aFrameReadBackAtAPositionIsOfTheSlotItNames()

  override fun createEngine(scope: CoroutineScope): EngineUnderTest =
    AppleEngineUnderTest(scope) { engine, occasion -> postInterruption(engine, occasion) }

  override fun createFailingItem(scope: CoroutineScope): FailingItem =
    FailingItem(appleEngineFailingItsFirstItem(scope), fixture.cutInTwo(fixtureFrameRate))

  override val fixture: Composition = appleFixtureComposition()

  override val bytesFixture: Composition = appleFixtureBytesComposition()

  override val claimsLiveParameterRedraw: Boolean = true

  override val fixtureFrameRate: FrameRate = FrameRate.of(FIXTURE_FRAME_RATE)

  override val relaxedSeekTolerance: Duration = NEAREST_SEEK_TOLERANCE

  override val stageableInterruptions: Set<Interruption> =
    setOf(Interruption.AudioFocusLost, Interruption.OutputRouteChanged, Interruption.AppBackgrounded)

  @Test
  fun `an interruption that ended leaves playback wanted`(): TestResult =
    playingThrough {
      postAudioSession(
        name = AVAudioSessionInterruptionNotification,
        key = AVAudioSessionInterruptionTypeKey,
        code = AVAudioSessionInterruptionTypeEnded,
      )
    }

  @Test
  fun `a route change that added a device leaves playback wanted`(): TestResult =
    playingThrough {
      postAudioSession(
        name = AVAudioSessionRouteChangeNotification,
        key = AVAudioSessionRouteChangeReasonKey,
        code = AVAudioSessionRouteChangeReasonNewDeviceAvailable,
      )
    }

  @Test
  fun `a rate change that somebody asked for leaves playback wanted`(): TestResult =
    playingThrough { engine ->
      postRateChange(engine.platformPlayer, AVPlayerRateDidChangeReasonSetRateCalled)
    }

  @Test
  fun `a repeated occasion reports one external change`(): TestResult =
    contractTest { scope ->
      for (occasion in stageableInterruptions) {
        val subject = createEngine(scope) as AppleEngineUnderTest
        withEngine(subject.engine) { recorder ->
          subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
          awaitContract("$occasion's engine to be ready") { recorder.lastState.hasComposition }

          subject.engine.play()
          awaitContract("playback to be wanted before $occasion") { recorder.lastState.playWhenReady }

          subject.stage(occasion)
          awaitContract("$occasion to reach the listener") { recorder.externalChanges.isNotEmpty() }

          subject.stage(occasion)
          subject.engine.drainCallbacks()

          recorder.externalChanges.map { it.playWhenReady } shouldBe listOf(false)
          recorder.lastState.playWhenReady shouldBe false
        }
      }
    }

  private fun playingThrough(post: (AvPlayerEngine) -> Unit): TestResult =
    contractTest { scope ->
      val subject = createEngine(scope) as AppleEngineUnderTest
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to be ready") { recorder.lastState.hasComposition }

        subject.engine.play()
        awaitContract("playback to be wanted") { recorder.lastState.playWhenReady }

        post(subject.engine)
        subject.engine.drainCallbacks()

        recorder.lastState.playWhenReady shouldBe true

        awaitContract("the clip to end") { recorder.events.any { it is PlaybackEvent.Ended } }
        subject.engine.drainCallbacks()
        recorder.externalChanges.shouldBeEmpty()
      }
    }
}

private fun postInterruption(
  engine: AvPlayerEngine,
  interruption: Interruption,
) {
  when (interruption) {
    Interruption.AudioFocusLost -> {
      postAudioSession(
        name = AVAudioSessionInterruptionNotification,
        key = AVAudioSessionInterruptionTypeKey,
        code = AVAudioSessionInterruptionTypeBegan,
      )
    }
    Interruption.OutputRouteChanged -> {
      postAudioSession(
        name = AVAudioSessionRouteChangeNotification,
        key = AVAudioSessionRouteChangeReasonKey,
        code = AVAudioSessionRouteChangeReasonOldDeviceUnavailable,
      )
    }
    Interruption.AppBackgrounded -> {
      postRateChange(engine.platformPlayer, AVPlayerRateDidChangeReasonAppBackgrounded)
    }
    else -> {
      throw NotImplementedError("iOS posts no notification for $interruption.")
    }
  }
}

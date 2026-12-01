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

/**
 * The shared engine contracts, run against real AVFoundation on the iOS simulator.
 *
 * All three occasions the iOS implementation watches are staged from the notification names and
 * `userInfo` keys the system itself posts, so what runs is the parsing in `AvInterruptions.ios.kt`:
 * an interruption whose type is `AVAudioSessionInterruptionTypeBegan`, a route change whose reason
 * is `AVAudioSessionRouteChangeReasonOldDeviceUnavailable`, and a rate change whose reason is
 * `AVPlayerRateDidChangeReasonAppBackgrounded`. The negative cases post the same three notifications
 * carrying the other codes, which a parser that fired on the name alone would fail.
 *
 * The rate change is posted with the engine's own player as the object, since that is what the
 * system posts it with and what the engine registered for.
 *
 * What is not covered here:
 * - [Interruption.IncomingCall] and [Interruption.MediaServicesReset], which need real telephony and
 *   a dead media daemon and so are in `UNSTAGEABLE_INTERRUPTIONS` for every platform.
 * - A real route change, which needs hardware to be unplugged. The route change posted here is
 *   synthetic, and nothing in the simulator changes an actual audio route.
 * - Real backgrounding, which needs an app lifecycle a test process does not have. The rate change
 *   posted here is synthetic.
 * - The concurrent decode session budget, which iOS enforces across every player in the process. It
 *   has no [Interruption] case, and the engine does nothing about it today.
 */
class IosEngineContractMediaTest : PlayerEngineContractTest() {
  init {
    pumpMainRunLoopDuringContracts()
  }

  // A limit of GitHub's macOS runners, not of the engine. Some runs the whole simulator slows down, and then waits
  // these make that take 2 to 8 s normally run past 20 s. A local simulator passes them every run. No simulator
  // daemon is busier on a slow run than on a fast one, and the Mac test process slows down on some runs too, so there
  // is nothing in the simulator to turn off. Metal compiles in the simulator went from 1 to 4 s to 21 and 53 s on one
  // slow run. The simulator skips these three, and macOS and the other backends still run them.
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

          // Playback is already unwanted, so the second posting has no edge to report.
          subject.stage(occasion)
          subject.engine.drainCallbacks()

          recorder.externalChanges.map { it.playWhenReady } shouldBe listOf(false)
          recorder.lastState.playWhenReady shouldBe false
        }
      }
    }

  /**
   * Plays the fixture, runs [post] against the engine's own player, and asserts that nothing about
   * playback moved.
   */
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

        // Read while the clip is still running, once the posting has reached the engine.
        recorder.lastState.playWhenReady shouldBe true

        // Nothing arrives late either. Reaching the end stops playback without reporting an external change.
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

package dev.jordond.filmstrip.player

import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import androidx.media3.transformer.CompositionPlayer
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.internal.bounds.syncNeighbours
import dev.jordond.filmstrip.player.contract.EngineUnderTest
import dev.jordond.filmstrip.player.contract.FailingItem
import dev.jordond.filmstrip.player.contract.Interruption
import dev.jordond.filmstrip.player.contract.PlayerEngineContractTest
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitStep
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.Media3PreviewPlan
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.lastSeekAccuracy
import dev.jordond.filmstrip.player.internal.loopWrapOf
import dev.jordond.filmstrip.player.internal.nearestSeekLanding
import dev.jordond.filmstrip.player.internal.platformPosition
import dev.jordond.filmstrip.player.internal.toMediaMs
import dev.jordond.filmstrip.transform.internal.KeyAsk
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.TestResult
import java.io.File
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class AndroidEngineContractMediaTest : PlayerEngineContractTest() {
  override fun createEngine(scope: CoroutineScope): EngineUnderTest = androidEngine(scope)

  override fun createFailingItem(scope: CoroutineScope): FailingItem {
    val source = File(contractContext().cacheDir, "vanishing.mp4")
    val clip = androidFixtureClip().shouldBeInstanceOf<MediaSource.Path>()
    File(clip.path).copyTo(source, overwrite = true)
    val failing =
      Composition(
        tracks = listOf(Track(listOf(Clip(MediaSource.ofPath(source.path), TimeRange.of(Duration.ZERO, CLIP_LENGTH))))),
      )
    return FailingItem(
      subject = AndroidEngineUnderTest(scope, VanishingSourcePlanner(source)),
      composition = failing,
      restoreSource = { File(clip.path).copyTo(source, overwrite = true) },
    )
  }

  override val fixture: Composition = androidFixtureComposition()

  override val bytesFixture: Composition = androidFixtureBytesComposition()

  override val claimsLiveParameterRedraw: Boolean = true

  override val fixtureFrameRate: FrameRate = FrameRate.of(FIXTURE_FRAME_RATE)

  override suspend fun plainClipEditPrepares(): Boolean = true

  override val stageableInterruptions: Set<Interruption> =
    setOf(Interruption.OutputRouteChanged)

  @Test
  fun itClaimsWhatCompositionPlayerReallyOffersAndNothingItDoesNot() =
    contractTest { scope ->
      val subject = androidEngine(scope)
      withEngine(subject.engine) {
        val features = subject.engine.features.all()

        features shouldContain PlayerFeature.FrameReadback
        features shouldContain PlayerFeature.FrameStepping
        features shouldContain PlayerFeature.LiveParameterRedraw
        features shouldContain PlayerFeature.AudioMonitoring

        features.contains(PlayerFeature.HdrPreview) shouldBe displayAdvertisesHdr()

        (subject.engine as Media3PlayerEngine).player.shouldBeInstanceOf<CompositionPlayer>()
      }
    }

  @Test
  fun disposingTwiceIsHarmlessAndDisposingMidLoadSupersedesTheLoad() =
    contractTest { scope ->
      val settled = createEngine(scope)
      settled.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
      settled.engine.dispose()
      settled.engine.dispose()

      val loading = createEngine(scope)
      val outcome =
        suspendCancellableCoroutine { continuation ->
          loading.engine.setComposition(SetCompositionRequest(fixture)) { result ->
            if (continuation.isActive) continuation.resume(result)
          }
          loading.engine.dispose()
        }

      outcome.shouldBeInstanceOf<SetCompositionResult.Superseded>()
    }

  @Test
  fun aRelaxedSeekLandsOnTheSharedLanding() =
    contractTest { scope ->
      val subject = androidEngine(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }

        val resolved =
          Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes())
            .plan(fixture, PreviewQualityPolicy.Full, ExportSpec())
            .shouldBeInstanceOf<PlanResult.Ready<Media3PreviewPlan>>()
            .plan.resolved
        val expected =
          resolved.nearestSeekLanding(
            NEAR_A_KEY,
            Duration.INFINITE,
          ) { source, ask -> source.syncNeighbours(ask) }
        subject.engine.seekTo(NEAR_A_KEY, SeekAccuracy.Nearest)
        awaitContract("the relaxed seek to land") { recorder.seekCompletions.isNotEmpty() }

        subject.engine.lastSeekAccuracy shouldBe SeekAccuracy.Nearest
        recorder.seekCompletions.last().position shouldBe expected.time
        expected.onKey shouldBe true
        val key =
          androidFixtureClip()
            .syncNeighbours(KeyAsk(expected.time, Duration.ZERO, expected.time))
            .shouldNotBeNull()
            .before
            .shouldNotBeNull()
        subject.engine.platformPosition shouldBe expected.keyAt.toMediaMs().milliseconds
        (subject.engine.platformPosition >= key.toMediaMs().milliseconds) shouldBe true
      }
    }

  @Test
  fun aFrameStepFromBetweenTwoFramesLandsOnTheOutputGrid() =
    contractTest { scope ->
      val subject = androidEngine(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val before = recorder.seekCompletions.size

        subject.engine.seekTo(OFF_GRID, SeekAccuracy.Exact)
        awaitContract("the seek between two frames to land") { recorder.seekCompletions.size == before + 1 }
        subject.engine.stepFrames(1)
        awaitContract("the frame step to land") { recorder.seekCompletions.size == before + 2 }

        val landing =
          outputSlotTime(outputSlotOf(OFF_GRID, FrameRate.of(FIXTURE_FRAME_RATE)) + 1, FrameRate.of(FIXTURE_FRAME_RATE))
        recorder.seekCompletions.last().position shouldBe landing
        subject.engine.platformPosition shouldBe landing.inWholeMilliseconds.milliseconds
      }
    }

  @Test
  fun aLoopRangeEndingJustPastASlotWrapsBeforeIt(): TestResult = wrapsOntoItsFirstSlot(LOOP_END_ROUNDS_DOWN)

  @Test
  fun aLoopRangeEndingJustShortOfASlotWrapsBeforeIt(): TestResult = wrapsOntoItsFirstSlot(LOOP_END_ROUNDS_UP)

  private fun wrapsOntoItsFirstSlot(end: Duration): TestResult =
    contractTest { scope ->
      val subject = androidEngine(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }

        val duration = recorder.lastState.duration ?: fail("The engine reported no duration to loop within.")
        val range =
          TimeRange.of(outputSlotTime(LOOP_FIRST_SLOT, FrameRate.of(FIXTURE_FRAME_RATE)) + FIXTURE_FRAME_STEP / 3, end)
        val wrap =
          loopWrapOf(range, duration, FrameRate.of(FIXTURE_FRAME_RATE)) ?: fail("The loop range has nothing to loop.")
        val firstSlot = outputSlotTime(wrap.firstSlot, FrameRate.of(FIXTURE_FRAME_RATE))
        wrap.reachesEnd shouldBe false
        wrap.lastSlot shouldBe LOOP_END_SLOT - 1

        val approach = outputSlotTime(wrap.lastSlot - APPROACH_SLOTS, FrameRate.of(FIXTURE_FRAME_RATE))
        val seeks = recorder.seekCompletions.size
        subject.engine.seekTo(approach, SeekAccuracy.Exact)
        awaitContract("the seek into the loop range to land") { recorder.seekCompletions.size > seeks }
        subject.engine.setLoopRange(range)

        val eventsMark = recorder.events.size
        val positionsMark = (recorder.playheads.size - 1).coerceAtLeast(0)
        subject.engine.play()
        awaitContract("playback to wrap twice") {
          val looped = recorder.events.drop(eventsMark).count { it is PlaybackEvent.RangeLooped }
          looped >= 2 && dropIndices(recorder.playheads.drop(positionsMark)).size >= 2
        }
        subject.engine.pause()
        awaitContract("the play axis to settle after pausing") { !recorder.lastState.playWhenReady }
        awaitStep("the engine to go quiet after pausing") { subject.awaitQuiet() }

        val since = recorder.events.drop(eventsMark)
        since.filterIsInstance<PlaybackEvent.Ended>().shouldBeEmpty()
        val looped = since.filterIsInstance<PlaybackEvent.RangeLooped>()
        looped.forEach { it.range shouldBe range }

        val positions = recorder.playheads.drop(positionsMark)
        val drops = dropIndices(positions)
        drops.map { index -> positions[index] }.forEach { it shouldBe firstSlot }
        drops.size shouldBe looped.size
        positions.drop(drops.first()).forEach { it shouldBeGreaterThanOrEqualTo firstSlot }
        positions.forEach { it shouldBeLessThan wrap.at }
      }
    }

  @Test
  fun playingThroughToTheEndReportsAnEndingAndNoExternalChange(): TestResult =
    contractTest { scope ->
      val subject = androidEngine(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to be ready") { recorder.lastState.hasComposition }

        subject.engine.seekTo(CLIP_LENGTH - NEAR_THE_END, SeekAccuracy.Exact)
        awaitContract("the seek near the end to land") { recorder.seekCompletions.isNotEmpty() }
        subject.engine.play()

        awaitContract("the composition to reach its end") {
          recorder.events.any { it is PlaybackEvent.Ended }
        }
        awaitStep("the engine to go quiet after the end") { subject.awaitQuiet() }

        recorder.externalChanges.shouldBeEmpty()
        recorder.lastState.playWhenReady shouldBe false
      }
    }

  @Test
  fun aSourceThatCannotBeReadFailsTheLoadAndReportsAnError() = failingLoad { androidFixtureBrokenComposition() }

  @Test
  fun aPlannerThatThrewFailsTheLoadAndReportsAnError() = failingLoad(::throwingEngine) { fixture }

  private fun failingLoad(
    build: (CoroutineScope) -> AndroidEngineUnderTest = ::androidEngine,
    composition: () -> Composition,
  ) = contractTest { scope ->
    val subject = build(scope)
    withEngine(subject.engine) { recorder ->
      val outcome = subject.engine.awaitComposition(composition())

      outcome.shouldBeInstanceOf<SetCompositionResult.Failure>()
      awaitContract("the status to leave Idle") { recorder.lastState.status is PlaybackStatus.Error }
      recorder.events.filterIsInstance<PlaybackEvent.Failed>().shouldNotBeEmpty()
      recorder.lastState.hasComposition shouldBe false
    }
  }

  private fun throwingEngine(scope: CoroutineScope): AndroidEngineUnderTest =
    AndroidEngineUnderTest(scope, ThrowingPlanner())

  private fun androidEngine(scope: CoroutineScope): AndroidEngineUnderTest = AndroidEngineUnderTest(scope)

  private fun displayAdvertisesHdr(): Boolean {
    val manager = contractContext().getSystemService(DisplayManager::class.java) ?: return false
    val display = manager.getDisplay(Display.DEFAULT_DISPLAY) ?: return false
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      display.mode.supportedHdrTypes.isNotEmpty()
    } else {
      @Suppress("DEPRECATION")
      display.hdrCapabilities?.supportedHdrTypes?.isNotEmpty() == true
    }
  }

  private companion object {
    val OFF_GRID: Duration = 717.milliseconds
    val NEAR_A_KEY: Duration = FIXTURE_SYNC_INTERVAL + 117.milliseconds

    val NEAR_THE_END: Duration = 300.milliseconds

    const val LOOP_FIRST_SLOT = 10L
    const val LOOP_END_SLOT = 28L

    val LOOP_END_ROUNDS_DOWN: Duration =
      outputSlotTime(LOOP_END_SLOT, FrameRate.of(FIXTURE_FRAME_RATE)) + FIXTURE_FRAME_STEP * 2 / 5
    val LOOP_END_ROUNDS_UP: Duration =
      outputSlotTime(LOOP_END_SLOT, FrameRate.of(FIXTURE_FRAME_RATE)) - FIXTURE_FRAME_STEP * 2 / 5

    const val APPROACH_SLOTS = 3

    fun dropIndices(readings: List<Duration>): List<Int> =
      (1 until readings.size).filter { index -> readings[index] < readings[index - 1] }
  }
}

private class VanishingSourcePlanner(
  private val source: File,
) : Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()) {
  private var vanished = false

  override suspend fun plan(
    composition: Composition,
    policy: PreviewQualityPolicy,
    exportSpec: ExportSpec,
  ): PlanResult<Media3PreviewPlan, PlaybackError> =
    super.plan(composition, policy, exportSpec).also {
      if (!vanished) source.delete()
      vanished = true
    }
}

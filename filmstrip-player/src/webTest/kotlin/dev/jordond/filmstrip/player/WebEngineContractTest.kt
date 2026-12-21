package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.contract.EngineUnderTest
import dev.jordond.filmstrip.player.contract.FailingItem
import dev.jordond.filmstrip.player.contract.Interruption
import dev.jordond.filmstrip.player.contract.PlayerEngineContractTest
import dev.jordond.filmstrip.player.contract.RebuildContract
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.awaitStep
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.cutInTwo
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.BrowserPreviewPlanner
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.loopWrapOf
import dev.jordond.filmstrip.webcodecs.BROWSER_AAC_ENCODER
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestResult
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class WebEngineContractTest : PlayerEngineContractTest() {
  override fun createEngine(scope: CoroutineScope): EngineUnderTest = WebEngineUnderTest(scope)

  override fun createFailingItem(scope: CoroutineScope): FailingItem {
    var failed = false
    val subject =
      WebEngineUnderTest(
        scope,
        drawFirstFrame = { preview, at ->
          val drawn = failed && preview.frameAt(at) != null
          failed = true
          drawn
        },
      )
    return FailingItem(subject, fixture.cutInTwo(fixtureFrameRate), refusedAtLoad = true)
  }

  override val fixture: Composition = webFixtureComposition()

  override val bytesFixture: Composition = fixture

  override val claimsLiveParameterRedraw: Boolean = true

  override val fixtureFrameRate: FrameRate = FrameRate.of(FIXTURE_FRAME_RATE)

  override val relaxedSeekTolerance: Duration = FIXTURE_SYNC_INTERVAL

  override val plainFixture: Composition = webFixtureComposition(audio = AudioSpec.Keep)

  override suspend fun plainClipEditPrepares(): Boolean =
    firstEffectRebuilds(plainFixture.withEffects(listOf(Brightness(FIRST_BRIGHTNESS))), ::pageDevice)

  override val stageableInterruptions: Set<Interruption> =
    setOf(Interruption.AutoplayBlocked, Interruption.AppBackgrounded)

  @Test
  fun `a composition with audio runs on the audio clock, or reports the refusal`() =
    contractTest { scope ->
      val subject = WebEngineUnderTest(scope, readDevice = ::pageDeviceWithAac)
      withEngine(subject.engine) { recorder ->
        subject.engine.features
          .supports(PlayerFeature.AudioMonitoring) shouldBe true

        subject.engine
          .awaitComposition(webFixtureComposition(audio = AudioSpec.Keep))
          .shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }

        subject.engine.setVolume(HALF_VOLUME)
        subject.engine.play()

        awaitContract("the audio clock to advance, or the browser to refuse it") {
          (recorder.playhead ?: Duration.ZERO) > Duration.ZERO || recorder.externalChanges.isNotEmpty()
        }

        when {
          recorder.externalChanges.isEmpty() -> {
            recorder.lastState.playWhenReady shouldBe true
          }
          else -> {
            recorder.externalChanges.map { it.playWhenReady } shouldBe listOf(false)
            recorder.lastState.playWhenReady shouldBe false
          }
        }
      }
    }

  @Test
  fun `a plain clip's first effect rebuilds on a device with no audio encoder`() = firstEffectOn(audio = emptyList())

  @Test
  fun `a plain clip's first effect swaps on a device with an AAC encoder`() =
    firstEffectOn(audio = listOf(BROWSER_AAC_ENCODER))

  @Test
  fun `a relaxed seek reports the sync sample's slot`() =
    contractTest { scope ->
      val subject = WebEngineUnderTest(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }

        for (at in eitherSideOf(MID_GOP_POSITION)) {
          val exact = slotTimeOf(at)
          val before = recorder.seekCompletions.size
          subject.engine.seekTo(at, SeekAccuracy.Nearest)
          awaitContract("the relaxed seek to $at to complete") { recorder.seekCompletions.size > before }

          val reported = recorder.seekCompletions.last().position
          slotTimeOf(reported) shouldBe reported
          reported shouldBeLessThanOrEqualTo exact
          reported shouldBeGreaterThanOrEqualTo exact - FIXTURE_SYNC_INTERVAL
          recorder.playhead shouldBe reported
          subject.engine.clockPosition shouldBe reported
          subject.engine.readback
            .awaitFrame(reported)
            .presentationTime shouldBe reported
        }
      }
    }

  @Test
  fun `a frame step from between two frames lands on the grid`() =
    contractTest { scope ->
      val subject = WebEngineUnderTest(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }

        for (at in eitherSideOf(MID_GOP_POSITION)) {
          val seeked = recorder.seekCompletions.size
          subject.engine.seekTo(at, SeekAccuracy.Exact)
          awaitContract("the seek to $at to complete") { recorder.seekCompletions.size > seeked }

          val landing =
            outputSlotTime(outputSlotOf(at, FrameRate.of(FIXTURE_FRAME_RATE)) + 1, FrameRate.of(FIXTURE_FRAME_RATE))
          val stepped = recorder.seekCompletions.size
          subject.engine.stepFrames(1)
          awaitContract("the frame step from $at to complete") { recorder.seekCompletions.size > stepped }

          recorder.seekCompletions.last().position shouldBe landing
          recorder.playhead shouldBe landing
        }
      }
    }

  @Test
  fun `a loop range ending before the composition wraps onto its first slot`() =
    contractTest { scope ->
      val subject = WebEngineUnderTest(scope)
      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(fixture).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val duration = recorder.lastState.duration ?: fail("The engine reported no duration to loop within.")

        val range = TimeRange.of(LOOP_START, LOOP_END)
        val wrap =
          loopWrapOf(range, duration, FrameRate.of(FIXTURE_FRAME_RATE))
            ?: fail("The loop range $range has nothing to loop.")
        wrap.reachesEnd shouldBe false
        val firstSlot = outputSlotTime(wrap.firstSlot, FrameRate.of(FIXTURE_FRAME_RATE))
        subject.engine.setLoopRange(range)

        val seeks = recorder.seekCompletions.size
        subject.engine.seekTo(LOOP_APPROACH, SeekAccuracy.Exact)
        awaitContract("the seek to $LOOP_APPROACH to complete") { recorder.seekCompletions.size > seeks }

        val eventsMark = recorder.events.size
        val positionsMark = recorder.playheads.size
        subject.engine.play()
        awaitContract("playback to wrap twice") {
          val looped = recorder.events.drop(eventsMark).count { it is PlaybackEvent.RangeLooped }
          looped >= 2 && dropIndices(recorder.playheads.drop(positionsMark)).size >= 2
        }
        subject.engine.pause()
        awaitStep("the engine to go quiet") { subject.engine.awaitQuiet() }

        val since = recorder.events.drop(eventsMark)
        since.filterIsInstance<PlaybackEvent.Ended>() shouldBe emptyList()
        val looped = since.filterIsInstance<PlaybackEvent.RangeLooped>()
        looped.forEach { it.range shouldBe range }

        val positions = recorder.playheads.drop(positionsMark)
        val drops = dropIndices(positions)
        drops.map { index -> positions[index] }.forEach { it shouldBe firstSlot }
        drops.size shouldBe looped.size
        positions.drop(drops.first()).forEach { it shouldBeGreaterThanOrEqualTo firstSlot }
        positions.forEach { it shouldBeLessThan duration }
      }
    }

  private fun firstEffectOn(audio: List<AudioEncoderCapability>): TestResult {
    val read: suspend () -> DeviceCapabilities = { pageDeviceWith(audio) }
    val edited = plainFixture.withEffects(listOf(Brightness(FIRST_BRIGHTNESS)))
    return RebuildContract({ scope -> WebEngineUnderTest(scope, readDevice = read) }, fixture, fixtureFrameRate)
      .plainClipEditHoldsTheTransport(
        plain = plainFixture,
        edited = edited,
        prepares = { firstEffectRebuilds(edited, read) },
      )
  }

  private companion object {
    const val HALF_VOLUME = 0.5f

    const val FIRST_BRIGHTNESS = 0.7f

    suspend fun firstEffectRebuilds(
      edited: Composition,
      read: suspend () -> DeviceCapabilities,
    ): Boolean =
      when (
        val result =
          BrowserPreviewPlanner(CONTRACT_COMPONENTS, read).plan(edited, PreviewQualityPolicy.Full, ExportSpec())
      ) {
        is PlanResult.Ready -> result.plan.resolved.output.audioCodec == AudioCodec.None
        is PlanResult.Refused -> fail("the preview refused the edited fixture: ${result.error.message}")
      }

    val LOOP_START: Duration = 700.milliseconds + FIXTURE_FRAME_STEP / 3
    val LOOP_END: Duration = 1000.milliseconds + FIXTURE_FRAME_STEP / 3
    val LOOP_APPROACH: Duration = 900.milliseconds

    fun dropIndices(readings: List<Duration>): List<Int> =
      (1 until readings.size).filter { index -> readings[index] < readings[index - 1] }

    fun eitherSideOf(anchor: Duration): List<Duration> {
      val slot = outputSlotOf(anchor, FrameRate.of(FIXTURE_FRAME_RATE))
      val last = outputSlotOf(CLIP_LENGTH, FrameRate.of(FIXTURE_FRAME_RATE)) - 1
      check(slot in 1 until last - 1) { "Slot $slot and the one after it are not strictly inside the fixture." }
      val time = outputSlotTime(slot, FrameRate.of(FIXTURE_FRAME_RATE))
      return listOf(time + FIXTURE_FRAME_STEP / 3, time - FIXTURE_FRAME_STEP / 3)
    }

    fun slotTimeOf(at: Duration): Duration =
      outputSlotTime(outputSlotOf(at, FrameRate.of(FIXTURE_FRAME_RATE)), FrameRate.of(FIXTURE_FRAME_RATE))
  }
}

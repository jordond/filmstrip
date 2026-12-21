package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.ContractRecorder
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitStep
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.FfmpegPlayerEngine
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class JvmTransportMediaTest {
  @Test
  fun `playing to the end reports Ended once and leaves playback unwanted`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)

      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to be ready") { recorder.lastState.hasComposition }

        subject.engine.play()
        awaitContract("playback to reach the end", timeout = END_BUDGET) {
          recorder.events.filterIsInstance<PlaybackEvent.Ended>().isNotEmpty()
        }
        awaitStep("every pump to finish") { subject.engine.awaitIdle() }

        recorder.events.filterIsInstance<PlaybackEvent.Ended>().size shouldBe 1
        recorder.lastState.playWhenReady shouldBe false
        recorder.lastState.status shouldBe PlaybackStatus.Ended
      }
    }

  @Test
  fun `a frame step moves the playhead by exactly one frame`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)
      val step = outputSlotTime(1, FIXTURE_RATE)

      withEngine(subject.engine) { recorder ->
        subject.engine.features.supports(PlayerFeature.FrameStepping) shouldBe true
        subject.engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }
        recorder.playhead shouldBe Duration.ZERO

        subject.engine.stepFrames(1)
        awaitContract("the step forward to land") { recorder.playhead == step }

        subject.engine.stepFrames(-1)
        awaitContract("the step back to land") { recorder.playhead == Duration.ZERO }

        subject.engine.stepFrames(-1)
        awaitStep("the engine to go quiet") { subject.engine.awaitQuiet() }
        recorder.playhead shouldBe Duration.ZERO
      }
    }

  @Test
  fun `a seek between two frames lands on the slot it rounds to`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)

      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }

        listOf(ROUNDS_DOWN, ROUNDS_UP).forEach { at ->
          val slot = outputSlotTime(outputSlotOf(at, FIXTURE_RATE), FIXTURE_RATE)
          val before = recorder.seekCompletions.size
          subject.engine.seekTo(at, SeekAccuracy.Exact)
          awaitContract("the seek to $at to complete") { recorder.seekCompletions.size > before }

          recorder.seekCompletions.last().position shouldBe slot
          recorder.playhead shouldBe slot
        }
      }
    }

  @Test
  fun `a relaxed seek reports the slot it settled on`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)
      val third = outputSlotTime(1, FIXTURE_RATE) / 3

      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }

        listOf(MID_GOP_POSITION + third, MID_GOP_POSITION + third * 2).forEach { at ->
          val landing = outputSlotTime(outputSlotOf(at, FIXTURE_RATE), FIXTURE_RATE)
          val before = recorder.seekCompletions.size
          subject.engine.seekTo(at, SeekAccuracy.Nearest)
          awaitContract("the relaxed seek to $at to complete") { recorder.seekCompletions.size > before }

          recorder.seekCompletions.last().position shouldBe landing
          subject.engine.readback
            .await(landing)
            .presentationTime shouldBe landing
        }
      }
    }

  @Test
  fun `playing presents every frame at its own slot's time`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)
      val positions = mutableListOf<Duration>()

      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(jvmFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to be ready") { recorder.lastState.hasComposition }
        val registration = subject.engine.addListener(PositionRecorder(positions))

        subject.engine.play()
        awaitContract("playback to reach the end", timeout = END_BUDGET) {
          recorder.events.filterIsInstance<PlaybackEvent.Ended>().isNotEmpty()
        }
        registration.cancel()
      }

      val reported = positions.filter { it < CLIP_LENGTH }
      val presented = reported.filterIndexed { index, at -> index == 0 || reported[index - 1] != at }
      val slots = presented.map { outputSlotOf(it, FIXTURE_RATE) }
      presented.zip(slots).forEach { (position, slot) -> position shouldBe outputSlotTime(slot, FIXTURE_RATE) }
      slots.zipWithNext().forEach { (earlier, later) -> later shouldBe earlier + 1 }
      slots.last() shouldBe outputSlotOf(CLIP_LENGTH, FIXTURE_RATE) - 1

      val window = outputSlotsOf(TimeRange.of(Duration.ZERO, CLIP_LENGTH), FIXTURE_RATE)
      presented.size shouldBe window.count()
    }

  @Test
  fun `a seek past the last frame lands on the last slot the file carries`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)
      val last = outputSlotTime(outputSlotOf(ROUNDS_UP_END, FIXTURE_RATE) - 1, FIXTURE_RATE)

      withEngine(subject.engine) { recorder ->
        val loaded = subject.engine.awaitComposition(jvmTrimmedComposition(ROUNDS_UP_END))
        loaded.shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }

        val before = recorder.seekCompletions.size
        subject.engine.seekTo(ROUNDS_UP_END, SeekAccuracy.Exact)
        awaitContract("the seek past the end to complete") { recorder.seekCompletions.size > before }

        recorder.seekCompletions.last().position shouldBe last
        recorder.playhead shouldBe last
      }
    }

  @Test
  fun `a readback read forward reports the slot it rounds to`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)

      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(jvmTwoClipComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }

        listOf(LATE_ROUNDS_DOWN, LATE_ROUNDS_UP).forEach { at ->
          val frame = subject.engine.readback.await(at)
          frame.presentationTime shouldBe outputSlotTime(outputSlotOf(at, FIXTURE_RATE), FIXTURE_RATE)
        }
      }
    }

  @Test
  fun `playing again after the end presents only slots the composition carries`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)

      withEngine(subject.engine) { recorder ->
        val loaded = subject.engine.awaitComposition(jvmVideoComposition(ROUNDS_DOWN_END))
        loaded.shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to be ready") { recorder.lastState.hasComposition }
        val duration = recorder.lastState.duration ?: fail("the engine reported no duration")
        val carried = outputSlotsOf(TimeRange.of(Duration.ZERO, duration), FIXTURE_RATE)

        val (played, replayed) = playTwiceToTheEnd(subject.engine, recorder)

        slotsPresented(played + replayed, duration).filterNot { it in carried }.shouldBeEmpty()
        slotsPresented(replayed, duration).shouldNotBeEmpty()
        recorder.events
          .filterIsInstance<PlaybackEvent.Ended>()
          .last()
          .finalPosition shouldBe duration
      }
    }

  @Test
  fun `playing again after a playback range ends presents only slots the range carries`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)
      val range = TimeRange.of(Duration.ZERO, ROUNDS_UP_END)
      val carried = outputSlotsOf(range, FIXTURE_RATE)

      withEngine(subject.engine) { recorder ->
        val loaded = subject.engine.awaitComposition(jvmVideoComposition(CLIP_LENGTH))
        loaded.shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to be ready") { recorder.lastState.hasComposition }
        subject.engine.setPlaybackRange(range)

        val (played, replayed) = playTwiceToTheEnd(subject.engine, recorder)

        slotsPresented(played + replayed, ROUNDS_UP_END).filterNot { it in carried }.shouldBeEmpty()
        slotsPresented(replayed, ROUNDS_UP_END).shouldNotBeEmpty()
        recorder.events
          .filterIsInstance<PlaybackEvent.Ended>()
          .last()
          .finalPosition shouldBe ROUNDS_UP_END
      }
    }

  @Test
  fun `a playback range plays exactly the slots it carries`() =
    contractTest { scope ->
      listOf(TimeRange.of(ROUNDS_DOWN, ROUNDS_DOWN_END), TimeRange.of(ROUNDS_UP, ROUNDS_UP_END)).forEach { range ->
        val subject = JvmEngineUnderTest(scope)
        val positions = mutableListOf<Duration>()

        withEngine(subject.engine) { recorder ->
          val loaded = subject.engine.awaitComposition(jvmVideoComposition(CLIP_LENGTH))
          loaded.shouldBeInstanceOf<SetCompositionResult.Success>()
          awaitContract("the first frame to land") { recorder.playhead != null }
          val registration = subject.engine.addListener(PositionRecorder(positions))

          subject.engine.setPlaybackRange(range)
          awaitContract("the seek to $range's start to complete") { recorder.seekCompletions.isNotEmpty() }
          subject.engine.play()
          awaitContract("playback to reach the end of $range", timeout = END_BUDGET) {
            recorder.events.filterIsInstance<PlaybackEvent.Ended>().isNotEmpty()
          }
          registration.cancel()
        }

        val played = slotsPresented(positions, checkNotNull(range.endExclusive)).distinct()
        played shouldBe outputSlotsOf(range, FIXTURE_RATE).toList()
      }
    }

  @Test
  fun `playing again after a sub-frame playback range ends never lands before its start`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)
      val range = TimeRange.of(SUB_FRAME_START, SUB_FRAME_END)
      val carried = setOf(outputSlotOf(range.start, FIXTURE_RATE))

      withEngine(subject.engine) { recorder ->
        val loaded = subject.engine.awaitComposition(jvmVideoComposition(CLIP_LENGTH))
        loaded.shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to be ready") { recorder.lastState.hasComposition }
        subject.engine.setPlaybackRange(range)

        val (played, replayed) = playTwiceToTheEnd(subject.engine, recorder)

        slotsPresented(played + replayed, SUB_FRAME_END).filterNot { it in carried }.shouldBeEmpty()
        slotsPresented(replayed, SUB_FRAME_END).shouldNotBeEmpty()
        recorder.events
          .filterIsInstance<PlaybackEvent.Ended>()
          .last()
          .finalPosition shouldBe SUB_FRAME_END
      }
    }

  private suspend fun playTwiceToTheEnd(
    engine: FfmpegPlayerEngine,
    recorder: ContractRecorder,
  ): Pair<List<Duration>, List<Duration>> {
    val positions = mutableListOf<Duration>()
    val registration = engine.addListener(PositionRecorder(positions))

    engine.play()
    awaitContract("playback to reach the end", timeout = END_BUDGET) {
      recorder.events.filterIsInstance<PlaybackEvent.Ended>().isNotEmpty()
    }
    awaitStep("every pump to finish") { engine.awaitIdle() }
    val played = positions.toList()

    engine.play()
    awaitContract("playing again to reach the end", timeout = END_BUDGET) {
      recorder.events.filterIsInstance<PlaybackEvent.Ended>().size > 1
    }
    registration.cancel()
    return played to positions.drop(played.size)
  }

  private companion object {
    val END_BUDGET = 30.seconds

    val ROUNDS_DOWN = 510.milliseconds
    val ROUNDS_UP = 525.milliseconds
    val LATE_ROUNDS_DOWN = 1_010.milliseconds
    val LATE_ROUNDS_UP = 1_025.milliseconds

    val ROUNDS_UP_END = 1_020.milliseconds

    val ROUNDS_DOWN_END = 1_010.milliseconds

    val SUB_FRAME_START = 510.milliseconds
    val SUB_FRAME_END = 515.milliseconds
  }
}

internal fun jvmVideoComposition(length: Duration): Composition =
  Composition(
    tracks =
      listOf(
        Track(
          listOf(Clip(MediaSource.ofPath(jvmFixtureClip()), TimeRange.of(Duration.ZERO, length))),
          content = TrackContent.Video,
        ),
      ),
  )

internal fun slotsPresented(
  positions: List<Duration>,
  end: Duration,
): List<Long> =
  positions
    .filter { it != end }
    .map { at -> outputSlotOf(at, FIXTURE_RATE).also { at shouldBe outputSlotTime(it, FIXTURE_RATE) } }

internal class PositionRecorder(
  private val positions: MutableList<Duration>,
) : EngineListener {
  override fun onStateChanged(state: PlayerState) = Unit

  override fun onEvent(event: PlaybackEvent) = Unit

  override fun onPosition(position: Duration) {
    positions += position
  }

  override fun onPreviewInfo(info: PreviewInfo) = Unit
}

private suspend fun PreviewFrameReadback.await(position: Duration): ReadbackFrame =
  suspendCancellableCoroutine { continuation ->
    val handle =
      requestFrame(position) { result ->
        if (!continuation.isActive) return@requestFrame
        when (result) {
          is ReadbackResult.Success -> continuation.resume(result.frame)
          is ReadbackResult.Failure -> continuation.resume(fail("the readback failed: ${result.error}"))
        }
      }
    continuation.invokeOnCancellation { handle.cancel() }
  }

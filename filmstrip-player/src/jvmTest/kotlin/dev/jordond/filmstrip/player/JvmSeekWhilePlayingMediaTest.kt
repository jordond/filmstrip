package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.FfmpegPreviewPlanner
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.transform.internal.heldTail
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class JvmSeekWhilePlayingMediaTest {
  @Test
  fun `a seek to the end while playing lands on the last slot`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)
      val composition = jvmAudioTailComposition()
      val tail = heldTailIn(composition)
      withClue("the audio outlasts the video, yet the composition holds no tail") { (!tail.isEmpty()).shouldBeTrue() }
      val last = outputSlotTime(tail.last, FIXTURE_RATE)

      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }
        val duration = recorder.lastState.duration ?: fail("the engine reported no duration")

        subject.engine.play()
        val before = recorder.seekCompletions.size
        subject.engine.seekTo(duration, SeekAccuracy.Exact)
        awaitContract("playback to reach the end", timeout = END_BUDGET) {
          recorder.events.filterIsInstance<PlaybackEvent.Ended>().isNotEmpty()
        }
        awaitContract("the seek to the end to complete") { recorder.seekCompletions.size > before }

        recorder.seekCompletions.last().position shouldBe last
        recorder.events
          .filterIsInstance<PlaybackEvent.Ended>()
          .single()
          .finalPosition shouldBe duration
        recorder.playhead shouldBe duration
      }
    }

  @Test
  fun `a seek into the held tail while playing lands on its own slot and plays the tail out`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)
      val composition = jvmAudioTailComposition()
      val tail = heldTailIn(composition)
      val slot = outputSlotOf(TAIL_SEEK, FIXTURE_RATE)
      val landing = outputSlotTime(slot, FIXTURE_RATE)
      val positions = mutableListOf<Duration>()
      withClue("$TAIL_SEEK lands on slot $slot, not inside the tail $tail") {
        (slot > tail.first && slot < tail.last).shouldBeTrue()
      }

      withEngine(subject.engine) { recorder ->
        subject.engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }
        val duration = recorder.lastState.duration ?: fail("the engine reported no duration")
        val registration = subject.engine.addListener(PositionRecorder(positions))

        subject.engine.play()
        val before = recorder.seekCompletions.size
        subject.engine.seekTo(TAIL_SEEK, SeekAccuracy.Exact)
        awaitContract("playback to reach the end", timeout = END_BUDGET) {
          recorder.events.filterIsInstance<PlaybackEvent.Ended>().isNotEmpty()
        }
        awaitContract("the seek into the tail to complete") { recorder.seekCompletions.size > before }
        registration.cancel()

        recorder.seekCompletions.last().position shouldBe landing
        val played = slotsPresented(positions.dropWhile { it != landing }, duration)
        played.filterIndexed { index, at -> index == 0 || played[index - 1] != at } shouldBe (slot..tail.last).toList()
        recorder.events
          .filterIsInstance<PlaybackEvent.Ended>()
          .single()
          .finalPosition shouldBe duration
      }
    }

  @Test
  fun `a seek whose process fails while playing lands on its own slot and fails`() =
    contractTest { scope ->
      val subject = JvmEngineUnderTest(scope)
      val source = File.createTempFile("filmstrip-vanishing", ".mp4").also { it.deleteOnExit() }
      File(jvmFixtureClip()).copyTo(source, overwrite = true)
      val landing = outputSlotTime(outputSlotOf(VANISHED_SEEK, FIXTURE_RATE), FIXTURE_RATE)

      withEngine(subject.engine) { recorder ->
        val loaded = subject.engine.awaitComposition(jvmVideoCompositionOf(source))
        loaded.shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }
        subject.engine.play()
        source.delete() shouldBe true
        val before = recorder.seekCompletions.size
        subject.engine.seekTo(VANISHED_SEEK, SeekAccuracy.Exact)
        awaitContract("playback to fail", timeout = END_BUDGET) {
          recorder.events.filterIsInstance<PlaybackEvent.Failed>().isNotEmpty()
        }
        awaitContract("the seek to complete") { recorder.seekCompletions.size > before }

        recorder.seekCompletions.last().position shouldBe landing
        recorder.events.filterIsInstance<PlaybackEvent.Ended>().shouldBeEmpty()
        val failed = recorder.events.filterIsInstance<PlaybackEvent.Failed>().single()
        failed.error.message shouldContain source.name
        recorder.lastState.status shouldBe PlaybackStatus.Error(failed.error)
        recorder.lastState.playWhenReady shouldBe true
        recorder.playhead shouldBe landing
      }
    }

  private companion object {
    val END_BUDGET = 30.seconds

    val TAIL_SEEK = 1_210.milliseconds

    val VANISHED_SEEK = 510.milliseconds
  }
}

private fun jvmAudioTailComposition(): Composition {
  val source = MediaSource.ofPath(jvmFixtureClip())
  return Composition(
    tracks =
      listOf(
        Track(listOf(Clip(source, TimeRange.of(Duration.ZERO, CLIP_LENGTH * 2 / 3)))),
        Track(listOf(Clip(source, TimeRange.of(Duration.ZERO, CLIP_LENGTH))), content = TrackContent.Audio),
      ),
  )
}

private fun jvmVideoCompositionOf(file: File): Composition =
  Composition(
    tracks =
      listOf(
        Track(
          listOf(Clip(MediaSource.ofPath(file.absolutePath), TimeRange.of(Duration.ZERO, CLIP_LENGTH))),
          content = TrackContent.Video,
        ),
      ),
  )

private suspend fun heldTailIn(composition: Composition): LongRange =
  when (
    val result =
      FfmpegPreviewPlanner(
        CONTRACT_COMPONENTS,
      ).plan(composition, PlayerConfig().qualityPolicy, ExportSpec())
  ) {
    is PlanResult.Ready -> result.plan.resolved.heldTail
    is PlanResult.Refused -> fail("the preview refused the composition: ${result.error}")
  }

package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStream
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitStep
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.FfmpegPlayerEngine
import dev.jordond.filmstrip.player.internal.FfmpegPreviewPlanner
import dev.jordond.filmstrip.player.internal.PreviewPlan
import dev.jordond.filmstrip.player.internal.frameRate
import dev.jordond.filmstrip.player.internal.loopWrapOf
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class JvmRangeEndMediaTest {
  @Test
  fun `a loop range plays exactly the slots it carries on every pass`() =
    contractTest { scope ->
      listOf(TimeRange.of(ROUNDS_DOWN, ROUNDS_DOWN_END), TimeRange.of(ROUNDS_UP, ROUNDS_UP_END)).forEach { range ->
        val subject = JvmEngineUnderTest(scope)
        val positions = mutableListOf<Duration>()

        withEngine(subject.engine) { recorder ->
          val loaded = subject.engine.awaitComposition(jvmVideoComposition(CLIP_LENGTH))
          loaded.shouldBeInstanceOf<SetCompositionResult.Success>()
          awaitContract("the first frame to land") { recorder.playhead != null }
          val registration = subject.engine.addListener(PositionRecorder(positions))

          subject.engine.setLoopRange(range)
          val before = recorder.seekCompletions.size
          subject.engine.seekTo(range.start, SeekAccuracy.Exact)
          awaitContract("the seek to $range's start to complete") { recorder.seekCompletions.size > before }
          subject.engine.play()
          awaitContract("$range to loop twice", timeout = PLAY_BUDGET) {
            recorder.events.filterIsInstance<PlaybackEvent.RangeLooped>().size >= 2
          }
          subject.engine.pause()
          registration.cancel()
        }

        val passes = passesOf(slotsPresented(positions, checkNotNull(range.endExclusive)))
        passes.take(2) shouldBe List(2) { outputSlotsOf(range, FIXTURE_RATE).toList() }
      }
    }

  @Test
  fun `a playback range ending at the composition's end plays through its last slot`() =
    contractTest { scope ->
      listOf(ROUNDS_DOWN_END, ROUNDS_UP_END).forEach { length ->
        val subject = JvmEngineUnderTest(scope)
        val positions = mutableListOf<Duration>()

        withEngine(subject.engine) { recorder ->
          val loaded = subject.engine.awaitComposition(jvmVideoComposition(length))
          loaded.shouldBeInstanceOf<SetCompositionResult.Success>()
          awaitContract("the first frame to land") { recorder.playhead != null }
          val duration = recorder.lastState.duration ?: fail("the engine reported no duration")
          val carried = outputSlotsOf(TimeRange.of(Duration.ZERO, duration), FIXTURE_RATE)
          val expected = (outputSlotOf(ROUNDS_DOWN, FIXTURE_RATE)..carried.last).toList()
          val registration = subject.engine.addListener(PositionRecorder(positions))

          val before = recorder.seekCompletions.size
          subject.engine.setPlaybackRange(TimeRange.of(ROUNDS_DOWN, duration))
          awaitContract("the seek to $ROUNDS_DOWN to complete") { recorder.seekCompletions.size > before }
          subject.engine.play()
          awaitContract("playback to reach the end of a $length composition", timeout = PLAY_BUDGET) {
            recorder.events.filterIsInstance<PlaybackEvent.Ended>().isNotEmpty()
          }
          awaitStep("every pump to finish") { subject.engine.awaitIdle() }
          registration.cancel()

          slotsPresented(positions, duration).distinct() shouldBe expected
          recorder.events
            .filterIsInstance<PlaybackEvent.Ended>()
            .single()
            .finalPosition shouldBe duration
          recorder.lastState.status shouldBe PlaybackStatus.Ended
        }
      }
    }

  @Test
  fun `a loop range with no end wraps after the composition's last slot`() =
    contractTest { scope ->
      listOf(ROUNDS_DOWN_END, ROUNDS_UP_END).forEach { length ->
        assertWrapsAtTheEnd(scope, length) { TimeRange.from(ROUNDS_DOWN) }
      }
    }

  @Test
  fun `a loop range ending at or past the composition's end wraps after its last slot`() =
    contractTest { scope ->
      listOf(ROUNDS_DOWN_END, ROUNDS_UP_END).forEach { length ->
        assertWrapsAtTheEnd(scope, length) { duration -> TimeRange.of(ROUNDS_DOWN, duration) }
        assertWrapsAtTheEnd(scope, length) { duration -> TimeRange.of(ROUNDS_DOWN, duration + PAST_THE_END) }
      }
    }

  @Test
  fun `a loop range the composition ends inside ends when its pump stops short of the last slot`() =
    contractTest { scope ->
      val range = TimeRange.from(ROUNDS_DOWN)
      val planner = StoppingPlanner(stopsAfter = outputSlotOf(STOPS_AFTER, FIXTURE_RATE))
      val engine = FfmpegPlayerEngine(parent = scope, planner = planner, config = PlayerConfig(), audio = null)
      val positions = mutableListOf<Duration>()

      withEngine(engine) { recorder ->
        engine.awaitComposition(jvmVideoComposition(CLIP_LENGTH)).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }
        val duration = recorder.lastState.duration ?: fail("the engine reported no duration")
        val wrap = loopWrapOf(range, duration, FIXTURE_RATE) ?: fail("$range has nothing to loop")
        wrap.reachesEnd shouldBe true
        withClue("the pump stops after slot ${planner.stopsAfter}, not inside ${wrap.firstSlot}..${wrap.lastSlot}") {
          (planner.stopsAfter > wrap.firstSlot && planner.stopsAfter < wrap.lastSlot).shouldBeTrue()
        }
        val registration = engine.addListener(PositionRecorder(positions))

        engine.setLoopRange(range)
        val before = recorder.seekCompletions.size
        engine.seekTo(range.start, SeekAccuracy.Exact)
        awaitContract("the seek to ${range.start} to complete") { recorder.seekCompletions.size > before }
        val opens = planner.opens
        engine.play()
        awaitContract("playback to end where its pump stopped", timeout = PLAY_BUDGET) {
          recorder.events.firstOrNull { it is PlaybackEvent.RangeLooped }?.let { fail("playback reported $it") }
          recorder.events.filterIsInstance<PlaybackEvent.Ended>().isNotEmpty()
        }
        awaitStep("every pump to finish") { engine.awaitIdle() }
        registration.cancel()

        recorder.events.filterIsInstance<PlaybackEvent.RangeLooped>().shouldBeEmpty()
        planner.opens shouldBe opens
        slotsPresented(positions, duration).distinct() shouldBe (wrap.firstSlot..planner.stopsAfter).toList()
        recorder.events
          .filterIsInstance<PlaybackEvent.Ended>()
          .single()
          .finalPosition shouldBe duration
        recorder.lastState.status shouldBe PlaybackStatus.Ended
      }
    }

  private suspend fun assertWrapsAtTheEnd(
    scope: CoroutineScope,
    length: Duration,
    rangeOf: (duration: Duration) -> TimeRange,
  ) {
    val subject = JvmEngineUnderTest(scope)
    val positions = mutableListOf<Duration>()

    withEngine(subject.engine) { recorder ->
      val loaded = subject.engine.awaitComposition(jvmVideoComposition(length))
      loaded.shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the first frame to land") { recorder.playhead != null }
      val duration = recorder.lastState.duration ?: fail("the engine reported no duration")
      val range = rangeOf(duration)
      val wrap = loopWrapOf(range, duration, FIXTURE_RATE) ?: fail("$range has nothing to loop")
      wrap.reachesEnd shouldBe true
      val registration = subject.engine.addListener(PositionRecorder(positions))

      subject.engine.setLoopRange(range)
      val before = recorder.seekCompletions.size
      subject.engine.seekTo(range.start, SeekAccuracy.Exact)
      awaitContract("the seek to ${range.start} to complete") { recorder.seekCompletions.size > before }
      subject.engine.play()
      awaitContract("$range to wrap twice on a $length composition", timeout = PLAY_BUDGET) {
        recorder.events.firstOrNull { it is PlaybackEvent.Ended }?.let { fail("playback reported $it, not a wrap") }
        recorder.events.filterIsInstance<PlaybackEvent.RangeLooped>().size >= 2
      }
      subject.engine.pause()
      registration.cancel()

      recorder.events.filterIsInstance<PlaybackEvent.RangeLooped>().forEach { it.range shouldBe range }
      val passes = passesOf(slotsPresented(positions, duration))
      passes.take(2) shouldBe List(2) { (wrap.firstSlot..wrap.lastSlot).toList() }
      recorder.lastState.status shouldNotBe PlaybackStatus.Ended
    }
  }

  private companion object {
    val PLAY_BUDGET = 30.seconds

    val PAST_THE_END = 500.milliseconds

    val ROUNDS_DOWN = 510.milliseconds
    val ROUNDS_UP = 525.milliseconds

    val ROUNDS_DOWN_END = 1_010.milliseconds

    val ROUNDS_UP_END = 1_020.milliseconds

    val STOPS_AFTER = 900.milliseconds
  }
}

private fun passesOf(slots: List<Long>): List<List<Long>> {
  val passes = mutableListOf<MutableList<Long>>()
  slots.forEach { slot ->
    val pass = passes.lastOrNull()
    when {
      pass != null && pass.last() == slot -> Unit
      pass != null && pass.last() + 1 == slot -> pass += slot
      else -> passes += mutableListOf(slot)
    }
  }
  return passes
}

private class StoppingPlanner(
  val stopsAfter: Long,
) : FfmpegPreviewPlanner(CONTRACT_COMPONENTS) {
  private val opened = AtomicInteger()

  val opens: Int get() = opened.get()

  override suspend fun open(
    plan: PreviewPlan,
    composition: Composition,
    at: Duration,
  ): PreviewStreamResult {
    opened.incrementAndGet()
    return when (val result = super.open(plan, composition, at)) {
      is PreviewStreamResult.Opened -> {
        PreviewStreamResult.Opened(StoppingStream(result.stream, plan.frameRate, stopsAfter))
      }
      is PreviewStreamResult.Refused -> {
        result
      }
    }
  }
}

private class StoppingStream(
  private val stream: PreviewStream,
  frameRate: FrameRate,
  private val lastSlot: Long,
) : PreviewStream by stream {
  private var slot = outputSlotOf(stream.startPosition, frameRate)

  override suspend fun next(): ByteArray? = if (slot > lastSlot) null else stream.next()?.also { slot++ }
}

package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.contract.ContractRecorder
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.AvPlayerEngine
import dev.jordond.filmstrip.player.internal.LoopWrap
import dev.jordond.filmstrip.player.internal.loopWrapOf
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.TestResult
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerTimeControlStatusPaused
import platform.AVFoundation.addBoundaryTimeObserverForTimes
import platform.AVFoundation.currentItem
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.removeTimeObserver
import platform.AVFoundation.timeControlStatus
import platform.AVFoundation.valueWithCMTime
import platform.CoreMedia.CMTimeMake
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSValue
import platform.darwin.dispatch_queue_create
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration

@OptIn(ExperimentalForeignApi::class)
class AppleLoopWrapMediaTest {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `a loop range ending just past a slot wraps before it`(): TestResult = wrapsOntoItsFirstSlot(LOOP_END_ROUNDS_DOWN)

  @Test
  fun `a loop range ending just short of a slot wraps before it`(): TestResult =
    wrapsOntoItsFirstSlot(LOOP_END_ROUNDS_UP)

  @Test
  fun `playback started on the native player wraps at the range end`(): TestResult =
    wrapsOntoItsFirstSlot(LOOP_END_ROUNDS_DOWN, outside = true)

  @Test
  fun `playback started on the native player wraps at an item end inside the range`(): TestResult =
    wrapsOntoItsFirstSlot(end = null, outside = true)

  @Test
  fun `a native pause just before an item end inside the range stays paused`(): TestResult = staysPaused()

  @Test
  fun `a native pause racing the item end notification stays paused`(): TestResult = staysPaused(raceEnd = true)

  @Test
  fun `a range changed while a wrap is in flight lands on the new range's first slot`(): TestResult =
    landsOnTheRangeStanding(
      TimeRange.of(outputSlotTime(MOVED_FIRST_SLOT, FrameRate.of(FIXTURE_FRAME_RATE)), LOOP_END_ROUNDS_DOWN),
    )

  @Test
  fun `a range cleared while a wrap is in flight keeps its landing`(): TestResult = landsOnTheRangeStanding(null)

  @Test
  fun `a frame step taken as a wrap fires steps on from the wrap's landing`(): TestResult =
    contractTest { scope ->
      val engine = AppleEngineUnderTest(scope) { _, _ -> }.engine
      withEngine(engine) { recorder ->
        val duration = loadFixture(engine, recorder)
        val range =
          TimeRange.of(
            outputSlotTime(LOOP_FIRST_SLOT, FrameRate.of(FIXTURE_FRAME_RATE)) + FIXTURE_FRAME_STEP / 3,
            LOOP_END_ROUNDS_UP,
          )
        val wrap =
          loopWrapOf(range, duration, FrameRate.of(FIXTURE_FRAME_RATE)) ?: fail("The loop range has nothing to loop.")
        approach(engine, recorder, wrap)
        engine.setLoopRange(range)

        var stepped = false
        val stepper =
          engine.addListener(
            OnLap {
              if (!stepped) {
                stepped = true
                engine.stepFrames(1)
              }
            },
          )

        val eventsMark = recorder.events.size
        engine.play()
        awaitContract("the step after the wrap to land") {
          recorder.events
            .drop(eventsMark)
            .dropWhile { it !is PlaybackEvent.RangeLooped }
            .count { it is PlaybackEvent.SeekCompleted } >= 2
        }
        engine.pause()
        stepper.cancel()
        awaitContract("the play axis to settle after pausing") { !recorder.lastState.playWhenReady }

        recorder.events
          .drop(eventsMark)
          .dropWhile { it !is PlaybackEvent.RangeLooped }
          .filterIsInstance<PlaybackEvent.SeekCompleted>()[1]
          .position shouldBe outputSlotTime(wrap.firstSlot + 1, FrameRate.of(FIXTURE_FRAME_RATE))
      }
    }

  @Test
  fun `a seek superseded by a load's seek leaves the playhead on the load's start`(): TestResult =
    contractTest { scope ->
      val engine = AppleEngineUnderTest(scope) { _, _ -> }.engine
      withEngine(engine) { recorder ->
        engine
          .awaitComposition(appleFixtureComposition(listOf(Brightness(DIM))))
          .shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val superseded = outputSlotTime(SUPERSEDED_SLOT, FrameRate.of(FIXTURE_FRAME_RATE))
        val start = outputSlotTime(LOAD_START_SLOT, FrameRate.of(FIXTURE_FRAME_RATE))
        val loads = engine.platformLoads

        val seeker = SeekOnPreviewInfo(engine, superseded)
        val registration = engine.addListener(seeker)
        seeker.armed = true
        val seeks = recorder.seekCompletions.size
        val positionsMark = recorder.playheads.size
        engine
          .awaitComposition(appleFixtureComposition(listOf(Brightness(BRIGHT))), startAt = start)
          .shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the superseded seek to complete") { recorder.seekCompletions.size > seeks }
        engine.drainCallbacks()
        registration.cancel()

        engine.platformLoads shouldBe loads
        val positions = recorder.playheads.drop(positionsMark)
        positions.shouldNotContain(superseded)
        positions.last() shouldBe start
      }
    }

  private fun staysPaused(raceEnd: Boolean = false): TestResult =
    contractTest { scope ->
      val engine = AppleEngineUnderTest(scope) { _, _ -> }.engine
      withEngine(engine) { recorder ->
        val duration = loadFixture(engine, recorder)
        val start = outputSlotOf(duration, FrameRate.of(FIXTURE_FRAME_RATE)) - END_LAP_SLOTS
        val range = TimeRange(outputSlotTime(start, FrameRate.of(FIXTURE_FRAME_RATE)) + FIXTURE_FRAME_STEP / 3, null)
        val wrap =
          loopWrapOf(range, duration, FrameRate.of(FIXTURE_FRAME_RATE)) ?: fail("The loop range has nothing to loop.")
        wrap.reachesEnd shouldBe true

        approach(engine, recorder, wrap)
        engine.setLoopRange(range)

        val player = engine.platformPlayer
        var paused = false
        val lastSlot = NSValue.valueWithCMTime(CMTimeMake(wrap.lastSlot, FIXTURE_FRAME_RATE))
        val token =
          player.addBoundaryTimeObserverForTimes(listOf(lastSlot), dispatch_queue_create("pause", null)) {
            if (raceEnd) {
              NSNotificationCenter.defaultCenter.postNotificationName(
                aName = AVPlayerItemDidPlayToEndTimeNotification,
                `object` = player.currentItem,
              )
            }
            player.pause()
            paused = true
          }

        val eventsMark = recorder.events.size
        val positionsMark = recorder.playheads.size
        try {
          player.play()
          awaitContract("the native player to be paused before the item end") { paused }
          engine.drainCallbacks()
        } finally {
          player.removeTimeObserver(token)
        }

        player.timeControlStatus shouldBe AVPlayerTimeControlStatusPaused
        recorder.events
          .drop(eventsMark)
          .filterIsInstance<PlaybackEvent.RangeLooped>()
          .shouldBeEmpty()
        val positions = recorder.playheads.drop(positionsMark)
        dropIndices(positions).shouldBeEmpty()
        positions.last() shouldBeLessThan wrap.at
      }
    }

  private fun wrapsOntoItsFirstSlot(
    end: Duration?,
    outside: Boolean = false,
  ): TestResult =
    contractTest { scope ->
      val engine = AppleEngineUnderTest(scope) { _, _ -> }.engine
      withEngine(engine) { recorder ->
        val duration = loadFixture(engine, recorder)
        val start =
          if (end ==
            null
          ) {
            outputSlotOf(duration, FrameRate.of(FIXTURE_FRAME_RATE)) - END_LAP_SLOTS
          } else {
            LOOP_FIRST_SLOT
          }
        val range = TimeRange(outputSlotTime(start, FrameRate.of(FIXTURE_FRAME_RATE)) + FIXTURE_FRAME_STEP / 3, end)
        val wrap =
          loopWrapOf(range, duration, FrameRate.of(FIXTURE_FRAME_RATE)) ?: fail("The loop range has nothing to loop.")
        val firstSlot = outputSlotTime(wrap.firstSlot, FrameRate.of(FIXTURE_FRAME_RATE))
        wrap.reachesEnd shouldBe (end == null)
        if (end != null) wrap.lastSlot shouldBe LOOP_END_SLOT - 1

        approach(engine, recorder, wrap)
        engine.setLoopRange(range)

        val eventsMark = recorder.events.size
        val positionsMark = recorder.playheads.size
        if (outside) engine.platformPlayer.play() else engine.play()
        awaitContract("playback to wrap twice and carry on") {
          val looped = recorder.events.drop(eventsMark).count { it is PlaybackEvent.RangeLooped }
          val positions = recorder.playheads.drop(positionsMark)
          val drops = dropIndices(positions)
          looped >= 2 && drops.size >= 2 && positions.last() > positions[drops.last()]
        }
        if (outside) {
          engine.platformPlayer.pause()
        } else {
          engine.pause()
          awaitContract("the play axis to settle after pausing") { !recorder.lastState.playWhenReady }
        }
        engine.drainCallbacks()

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

  private fun landsOnTheRangeStanding(next: TimeRange?): TestResult =
    contractTest { scope ->
      val engine = AppleEngineUnderTest(scope) { _, _ -> }.engine
      withEngine(engine) { recorder ->
        val duration = loadFixture(engine, recorder)
        val range =
          TimeRange.of(
            outputSlotTime(LOOP_FIRST_SLOT, FrameRate.of(FIXTURE_FRAME_RATE)) + FIXTURE_FRAME_STEP / 3,
            LOOP_END_ROUNDS_UP,
          )
        val wrap =
          loopWrapOf(range, duration, FrameRate.of(FIXTURE_FRAME_RATE)) ?: fail("The loop range has nothing to loop.")
        val landingWrap = next?.let { loopWrapOf(it, duration, FrameRate.of(FIXTURE_FRAME_RATE)) } ?: wrap
        val landing = outputSlotTime(landingWrap.firstSlot, FrameRate.of(FIXTURE_FRAME_RATE))
        if (next != null) landingWrap.firstSlot shouldBeLessThan wrap.firstSlot

        approach(engine, recorder, wrap)
        engine.setLoopRange(range)

        var moved = false
        val mover =
          engine.addListener(
            OnLap {
              if (!moved) {
                moved = true
                engine.setLoopRange(next)
              }
            },
          )

        val eventsMark = recorder.events.size
        engine.play()
        awaitContract("the wrap's seek to land") {
          recorder.events.drop(eventsMark).any { it is PlaybackEvent.SeekCompleted }
        }
        engine.pause()
        mover.cancel()
        awaitContract("the play axis to settle after pausing") { !recorder.lastState.playWhenReady }

        val since = recorder.events.drop(eventsMark)
        val landed = since.indexOfFirst { it is PlaybackEvent.SeekCompleted }
        since[landed].shouldBeInstanceOf<PlaybackEvent.SeekCompleted>().position shouldBe landing
        val laps = since.take(landed).filterIsInstance<PlaybackEvent.RangeLooped>()
        laps shouldHaveSize 1
        laps.single().range shouldBe range
      }
    }

  private suspend fun loadFixture(
    engine: AvPlayerEngine,
    recorder: ContractRecorder,
  ): Duration {
    engine.awaitComposition(appleFixtureComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
    awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
    return recorder.lastState.duration ?: fail("The engine reported no duration to loop within.")
  }

  private suspend fun approach(
    engine: AvPlayerEngine,
    recorder: ContractRecorder,
    wrap: LoopWrap,
  ) {
    val approach = outputSlotTime(wrap.lastSlot - APPROACH_SLOTS, FrameRate.of(FIXTURE_FRAME_RATE))
    approach shouldBeGreaterThan outputSlotTime(wrap.firstSlot, FrameRate.of(FIXTURE_FRAME_RATE))
    val seeks = recorder.seekCompletions.size
    engine.seekTo(approach, SeekAccuracy.Exact)
    awaitContract("the seek into the loop range to land") { recorder.seekCompletions.size > seeks }
  }

  private class OnLap(
    private val block: () -> Unit,
  ) : EngineListener {
    override fun onStateChanged(state: PlayerState) = Unit

    override fun onEvent(event: PlaybackEvent) {
      if (event is PlaybackEvent.RangeLooped) block()
    }

    override fun onPosition(position: Duration) = Unit

    override fun onPreviewInfo(info: PreviewInfo) = Unit
  }

  private class SeekOnPreviewInfo(
    private val engine: AvPlayerEngine,
    private val target: Duration,
  ) : EngineListener {
    var armed: Boolean = false

    override fun onStateChanged(state: PlayerState) = Unit

    override fun onEvent(event: PlaybackEvent) = Unit

    override fun onPosition(position: Duration) = Unit

    override fun onPreviewInfo(info: PreviewInfo) {
      if (!armed) return
      armed = false
      engine.seekTo(target, SeekAccuracy.Exact)
    }
  }

  private companion object {
    const val LOOP_FIRST_SLOT = 10L
    const val LOOP_END_SLOT = 28L

    const val MOVED_FIRST_SLOT = 4L

    const val END_LAP_SLOTS = 10L

    val LOOP_END_ROUNDS_DOWN: Duration =
      outputSlotTime(LOOP_END_SLOT, FrameRate.of(FIXTURE_FRAME_RATE)) + FIXTURE_FRAME_STEP * 2 / 5
    val LOOP_END_ROUNDS_UP: Duration =
      outputSlotTime(LOOP_END_SLOT, FrameRate.of(FIXTURE_FRAME_RATE)) - FIXTURE_FRAME_STEP * 2 / 5

    const val APPROACH_SLOTS = 3

    const val SUPERSEDED_SLOT = 30L
    const val LOAD_START_SLOT = 12L

    const val DIM = 0.4f
    const val BRIGHT = 1.4f

    fun dropIndices(readings: List<Duration>): List<Int> =
      (1 until readings.size).filter { index -> readings[index] < readings[index - 1] }
  }
}

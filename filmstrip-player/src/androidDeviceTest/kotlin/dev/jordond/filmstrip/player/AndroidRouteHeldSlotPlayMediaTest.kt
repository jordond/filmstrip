package dev.jordond.filmstrip.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.test.core.app.ActivityScenario
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.internal.route.FRAME_PROCESSOR_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.player.CodedSources.shownCode
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(InternalFilmstripApi::class)
class AndroidRouteHeldSlotPlayMediaTest {
  @BeforeTest
  fun needsTheRoute() {
    assumeTrue(Build.VERSION.SDK_INT >= FRAME_PROCESSOR_MIN_SDK)
  }

  @Test
  fun aTwentyFourFrameClipOnAThirtyFrameTimelinePlaysEverySlotOnceAtItsOwnTime() =
    playsEverySlot(Shape.TwentyFourOnThirty)

  @Test
  fun aClipAtHalfSpeedPlaysEverySlotOnceAtItsOwnTime() = playsEverySlot(Shape.Half)

  @Test
  fun anOffSlotPausedSeekOnTwentyFourOnThirtyShowsTheSlotItReports() = offSlotSeeks(Shape.TwentyFourOnThirty)

  @Test
  fun anOffSlotPausedSeekOnThirtyOnThirtyShowsTheSlotItReports() = offSlotSeeks(Shape.ThirtyOnThirty)

  @Test
  fun aPausedFreshLoadOnTheFirstSlotOfAHoldShowsThatSlotOnTheRoute() = freshLoadShowsFirstSlot(Media3Route.TwoInput)

  @Test
  fun aPausedFreshLoadOnTheFirstSlotOfAHoldShowsThatSlotOnTheSingleInputRoute() =
    freshLoadShowsFirstSlot(Media3Route.Single)

  private fun freshLoadShowsFirstSlot(route: Media3Route) {
    onPreview(Shape.Half, readied = false, route = route) { rig ->
      val log = rig.engine.frameLog
      log.start()
      rig.attach()
      withClue("the preview is not on $route") { rig.engine.previewRoute shouldBe route }
      awaitOrFail("the loaded preview to reach the screen") { rig.view.shownCode() != CodedSources.NO_CODE }
      delay(SETTLE)
      val slots = log.stop().frames.map { rig.shape.slotOfUs(it.presentationTimeUs) }

      withClue("a paused fresh load drew slots $slots") {
        slots.shouldNotBeEmpty()
        slots.distinct() shouldContainExactly listOf(0)
      }
      rig.view.shownCode() shouldBe rig.shape.expectedCodes().first()
    }
  }

  @Test
  fun aQuarterTurnOfAPausedRoutePreviewRebuildsItsPlayerAndDrawsTheTurnedFrame() =
    onPreview(Shape.ThirtyOnThirty) { rig ->
      rig.seekPaused(rig.shape.slotTime(MIDDLE_SLOT))
      val dimmed = rig.timedChange(rig.shape.edit(listOf(Brightness(DIM))))
      val loads = rig.engine.platformLoads
      val turned = rig.timedChange(rig.shape.edit(listOf(Rotate(QUARTER))))
      Log.i(TAG, "rotation rebuild ms=$turned same-size change ms=$dimmed api=${Build.VERSION.SDK_INT}")

      rig.engine.platformLoads shouldBe loads + 1
      awaitOrFail("the turned frame to fill the portrait buffer") {
        rig.view.shownCode() == CodedSources.NO_CODE
      }
    }

  @Test
  fun aPlayFromRestOnTheRouteReachesTheScreen() = playFromRestCost(Media3Route.TwoInput)

  @Test
  fun aPlayFromRestOnTheSingleInputRouteReachesTheScreen() = playFromRestCost(Media3Route.Single)

  private fun playFromRestCost(route: Media3Route) {
    onPreview(Shape.TwentyFourOnThirty, route = route) { rig ->
      withClue("the preview is not on $route") { rig.engine.previewRoute shouldBe route }
      val took =
        REST_SLOTS
          .map { slot ->
            rig.seekPaused(rig.shape.slotTime(slot))
            val log = rig.engine.frameLog
            log.start()
            val asked = SystemClock.elapsedRealtimeNanos()
            rig.player.play()
            delay(REST_PLAY)
            rig.player.pause()
            val first =
              withClue("no frame reached the screen after a play from slot $slot") {
                log
                  .stop()
                  .frames
                  .firstOrNull()
                  .shouldNotBeNull()
              }
            ((first.handedNanos - asked) / NANOS_PER_MILLI).toLong()
          }.sorted()
      Log.i(TAG, "play from rest $route api=${Build.VERSION.SDK_INT} ms=$took median=${took[took.size / 2]}")
      took.size shouldBe REST_SLOTS.size
    }
  }

  private fun playsEverySlot(shape: Shape) =
    onPreview(shape) { rig ->
      val expected = shape.expectedCodes()
      rig.seekPaused(Duration.ZERO)
      val seen = CopyOnWriteArrayList<Int>()
      val log = rig.engine.frameLog
      val switches = RefreshSwitches(rig.view)
      log.start()
      val sampler =
        launch(Dispatchers.Default) {
          while (isActive) {
            val code = rig.view.shownCode()
            if (code != CodedSources.NO_CODE && seen.lastOrNull() != code) seen += code
          }
        }
      rig.player.play()
      awaitOrFail("the play to end", PLAY_BUDGET) { rig.ended() }
      delay(SETTLE)
      sampler.cancelAndJoin()
      val handed = log.stop().frames
      val switchedAt = switches.stop()

      val clip = handed.filter { shape.slotOfUs(it.presentationTimeUs) >= shape.leadSlots }
      val slots = clip.map { shape.slotOfUs(it.presentationTimeUs) }
      val reach = (shape.slotMs * SWITCH_REACH_SLOTS * NANOS_PER_MILLI).toLong()
      val steady =
        clip.zipWithNext().filter { (a, b) ->
          switchedAt.none { it.nanos in (a.handedNanos - reach)..(b.handedNanos + reach) }
        }
      val intervalsMs = clip.zipWithNext().map { (a, b) -> (b.handedNanos - a.handedNanos) / NANOS_PER_MILLI }
      val steadyMs = steady.map { (a, b) -> (b.handedNanos - a.handedNanos) / NANOS_PER_MILLI }
      val inRange = steadyMs.count { abs(it - shape.slotMs) <= HALF_VSYNC_MS }
      Log.i(
        TAG,
        "${shape.name} api=${Build.VERSION.SDK_INT} slots=$slots intervals=$intervalsMs " +
          "switches=${switchedAt.map { it.hz }} seen=$seen",
      )

      val clipSlots = (shape.leadSlots until expected.size).toList()
      val clipCodes = expected.drop(shape.leadSlots).runs()
      val shownCodes = seen.filter { it < Shape.OPENING_BASE }.runs()
      if (lateFramesDropUnreported) {
        withClue("slots drawn $slots") {
          slots.shouldNotBeEmpty()
          slots.zipWithNext().all { (a, b) -> b > a }.shouldBeTrue()
          clipSlots.containsAll(slots).shouldBeTrue()
        }
        withClue("codes on screen $seen against nearestSourceFrame $clipCodes") {
          shownCodes.isInOrderWithin(clipCodes).shouldBeTrue()
        }
        return@onPreview
      }
      withClue("slots drawn $slots") { slots shouldContainExactly clipSlots }
      withClue("display intervals $intervalsMs away from refresh switches $switchedAt") {
        steadyMs.none { it < MIN_INTERVAL_MS }.shouldBeTrue()
        inRange * 100 shouldBeGreaterThanOrEqual steadyMs.size * IN_RANGE_PERCENT
      }
      withClue("codes on screen $seen against nearestSourceFrame $clipCodes") {
        shownCodes shouldContainExactly clipCodes
      }
    }

  private fun offSlotSeeks(shape: Shape) =
    onPreview(shape) { rig ->
      val expected = shape.expectedCodes()
      val rate = FrameRate.of(TIMELINE_RATE)
      for (slot in OFF_SLOT_SEEKS) {
        for (share in OFF_SLOT_SHARES) {
          val position = shape.slotTime(slot) + rate.period * share
          rig.seekPaused(position)
          delay(SETTLE)
          val reported = outputSlotOf(rig.player.currentPosition(), rate).toInt()
          val shown = rig.view.shownCode()
          Log.i(TAG, "${shape.name} api=${Build.VERSION.SDK_INT} offslot $position reported=$reported code=$shown")

          withClue("a seek to $position") {
            reported shouldBe outputSlotOf(position, rate).toInt()
            shown shouldBe expected[reported]
          }
        }
      }
    }

  private fun onPreview(
    shape: Shape,
    readied: Boolean = true,
    route: Media3Route = Media3Route.TwoInput,
    body: suspend CoroutineScope.(Rig) -> Unit,
  ) = runTest(timeout = TIMEOUT) {
    withContext(Dispatchers.Default) {
      ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
        var host: SurfaceHostActivity? = null
        scenario.onActivity { host = it }
        val activity = withClue("the host activity never started") { host.shouldNotBeNull() }
        withClue("the host window produced no surface") { activity.awaitSurface().shouldBeTrue() }
        activity.resizeSurface(WIDE.width, WIDE.height)
        awaitOrFail("the view to take its shape") { activity.surfaceView.width == WIDE.width }
        val player = contractFilmstrip(pickerOf(route)) { playerBackend() }.preview(shape.edit())
        val events = CopyOnWriteArrayList<PlaybackEvent>()
        val collector = launch { player.events.collect { events += it } }
        try {
          val rig = Rig(activity.surfaceView, player, events, shape)
          if (readied) rig.ready()
          body(rig)
        } finally {
          collector.cancel()
          player.close()
        }
      }
    }
  }

  private class Rig(
    val view: SurfaceView,
    val player: VideoPlayer,
    val events: List<PlaybackEvent>,
    val shape: Shape,
  ) {
    val engine: Media3PlayerEngine
      get() = withClue("no engine") { (player.engine() as? Media3PlayerEngine).shouldNotBeNull() }

    suspend fun attach() {
      player.attachPreviewSurface(view)
      awaitOrFail("the preview to become ready") { player.state.value.status == PlaybackStatus.Ready }
    }

    suspend fun ready() {
      attach()
      player.play()
      awaitOrFail("the composition to render") { events.any { it is PlaybackEvent.FirstFrameRendered } }
      player.pause()
      delay(SETTLE)
    }

    suspend fun seekPaused(at: Duration) {
      val before = events.count { it is PlaybackEvent.SeekCompleted }
      player.seekTo(at, SeekAccuracy.Exact)
      awaitOrFail("the seek to $at to land") { events.count { it is PlaybackEvent.SeekCompleted } > before }
      delay(SETTLE)
    }

    fun ended(): Boolean =
      player.state.value.status == PlaybackStatus.Ended ||
        player.currentPosition() >= shape.duration - 1.milliseconds

    suspend fun timedChange(next: Composition): Long {
      val before = player.frameRevision().first()
      val started = SystemClock.elapsedRealtime()
      player.setComposition(next)
      awaitOrFail("the changed frame to be drawn") { player.frameRevision().first() > before }
      return SystemClock.elapsedRealtime() - started
    }
  }

  private class RefreshSwitch(
    val nanos: Long,
    val hz: Float,
  ) {
    override fun toString(): String = "${hz}Hz@${nanos / NANOS_PER_MILLI.toLong()}ms"
  }

  private class RefreshSwitches(
    view: SurfaceView,
  ) : DisplayManager.DisplayListener {
    private val displays = view.context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val displayId = checkNotNull(view.display).displayId
    private val seen = CopyOnWriteArrayList<RefreshSwitch>()

    @Volatile
    private var hz = checkNotNull(view.display).refreshRate

    init {
      displays.registerDisplayListener(this, Handler(Looper.getMainLooper()))
    }

    fun stop(): List<RefreshSwitch> {
      displays.unregisterDisplayListener(this)
      return seen.toList()
    }

    override fun onDisplayChanged(id: Int) {
      if (id != displayId) return
      val now = SystemClock.elapsedRealtimeNanos()
      val rate = displays.getDisplay(id)?.refreshRate ?: return
      if (rate != hz) {
        hz = rate
        seen += RefreshSwitch(now, rate)
      }
    }

    override fun onDisplayAdded(id: Int) = Unit

    override fun onDisplayRemoved(id: Int) = Unit
  }

  private enum class Shape(
    val speed: Double,
    val sourceRate: Int,
    val length: Duration,
    val lead: Duration,
  ) {
    TwentyFourOnThirty(1.0, 24, 1.seconds, 500.milliseconds),
    Half(0.5, TIMELINE_RATE, 500.milliseconds, Duration.ZERO),
    ThirtyOnThirty(1.0, TIMELINE_RATE, 1.seconds, Duration.ZERO),
    ;

    val rate: FrameRate get() = FrameRate.of(TIMELINE_RATE)

    val slotMs: Double get() = rate.period.inWholeMicroseconds / MICROS_PER_MILLI

    val leadSlots: Int get() = outputSlotOf(lead, rate).toInt()

    val duration: Duration get() = lead + length / speed

    fun slotTime(slot: Int): Duration = outputSlotTime(slot.toLong(), rate)

    fun slotOfUs(us: Long): Int = outputSlotOf(us.microseconds, rate).toInt()

    fun edit(effects: List<EffectSpec> = emptyList()): Composition {
      val clip =
        Clip(
          MediaSource.ofPath(CodedSources.source(sourceRate, SOURCE_FRAMES).path),
          TimeRange.of(Duration.ZERO, length),
          effects = effects,
          speed = ClipSpeed.Constant(speed),
        )
      val opening =
        Clip(
          MediaSource.ofPath(CodedSources.source(TIMELINE_RATE, SOURCE_FRAMES, OPENING_BASE).path),
          TimeRange.of(Duration.ZERO, lead),
        )
      return Composition(listOf(Track(if (lead > Duration.ZERO) listOf(opening, clip) else listOf(clip))))
    }

    fun expectedCodes(): List<Int> {
      val opening = CodedSources.sampleTimes(CodedSources.source(TIMELINE_RATE, SOURCE_FRAMES, OPENING_BASE))
      val samples = CodedSources.sampleTimes(CodedSources.source(sourceRate, SOURCE_FRAMES))
      return (0 until outputSlotOf(duration, rate).toInt()).map { slot ->
        if (slot < leadSlots) {
          val time =
            sourceTimeOfSlot(Duration.ZERO, Duration.ZERO, UNIT_STEPS, slot.toLong(), rate, Duration.ZERO)
          OPENING_BASE + checkNotNull(nearestSourceFrame(opening, time))
        } else {
          val steps = steadySpeedSteps(speed, Duration.INFINITE)
          val time = sourceTimeOfSlot(Duration.ZERO, lead, steps, slot.toLong(), rate, Duration.ZERO)
          checkNotNull(nearestSourceFrame(samples, time))
        }
      }
    }

    companion object {
      const val OPENING_BASE = 200
      val UNIT_STEPS = steadySpeedSteps(1.0, Duration.INFINITE)
    }
  }

  private companion object {
    const val TAG = "RouteHeldSlots"
    const val TIMELINE_RATE = 30
    const val SOURCE_FRAMES = 40
    const val MIDDLE_SLOT = 15
    const val HALF_VSYNC_MS = 1000.0 / 60
    const val MIN_INTERVAL_MS = 16.0
    const val IN_RANGE_PERCENT = 95
    const val SWITCH_REACH_SLOTS = 2
    const val NANOS_PER_MILLI = 1_000_000.0
    const val MICROS_PER_MILLI = 1_000.0
    const val QUARTER = 90
    const val DIM = 0.4f
    val OFF_SLOT_SEEKS = listOf(18, 22, 25)
    val REST_SLOTS = listOf(8, 9, 12, 15, 18, 20, 22, 25, 28, 30)
    val REST_PLAY = 300.milliseconds
    val OFF_SLOT_SHARES = listOf(0.3, 0.7)
    val SETTLE = 700.milliseconds
    val PLAY_BUDGET = 10.seconds
    val TIMEOUT = 4.minutes
  }
}

private fun List<Int>.runs(): List<Int> =
  fold(mutableListOf()) { runs, code -> runs.apply { if (lastOrNull() != code) add(code) } }

private fun List<Int>.isInOrderWithin(whole: List<Int>): Boolean {
  val rest = whole.iterator()
  return all { code -> rest.asSequence().any { it == code } }
}

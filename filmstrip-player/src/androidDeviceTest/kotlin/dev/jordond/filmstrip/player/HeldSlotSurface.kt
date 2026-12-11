package dev.jordond.filmstrip.player

import android.os.SystemClock
import android.view.SurfaceView
import androidx.media3.transformer.CompositionPlayer
import androidx.test.core.app.ActivityScenario
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.internal.bounds.syncNeighbours
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.internal.HandedFrame
import dev.jordond.filmstrip.player.internal.HandedFrames
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.Media3PreviewPlan
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.nearestSeekLanding
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.test.compareFrames
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

internal enum class Case(
  internal val speed: Double,
  internal val sourceRate: Int?,
) {
  Full(1.0, null),
  Half(0.5, null),
  Quarter(0.25, null),
  Slower(1.0, SLOWER_RATE),
  ;

  internal val lead: Duration get() = if (sourceRate == null) Duration.ZERO else LEAD

  suspend fun source(): MediaSource =
    sourceRate?.let { AndroidShortClips.sourceAt(FrameRate.of(it)) } ?: androidFixtureClip()

  fun edit(
    source: MediaSource,
    effects: List<Brightness> = emptyList(),
    audio: AudioLevel = AudioLevel.Inherit,
  ): Composition {
    val clip =
      Clip(
        source,
        TimeRange.of(Duration.ZERO, CLIP_LENGTH),
        effects = listOf(FIXTURE_PAN),
        speed = ClipSpeed.Constant(speed),
        audio = audio,
      )
    val opening = Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, lead))
    return Composition(
      tracks = listOf(Track(if (sourceRate == null) listOf(clip) else listOf(opening, clip))),
      effects = effects,
    )
  }

  fun frames(): List<Int> {
    val rate = sourceRate ?: FIXTURE_FRAME_RATE
    val samples = (0..SOURCE_FRAMES).map { FIXTURE_FRAME_STEP * FIXTURE_FRAME_RATE / rate * it }
    val leadSlots = outputSlotOf(lead, FrameRate.of(FIXTURE_FRAME_RATE)).toInt()
    val slots = outputSlotOf(lead + CLIP_LENGTH / speed, FrameRate.of(FIXTURE_FRAME_RATE)).toInt()
    return (0 until slots).map { slot ->
      if (slot < leadSlots) {
        -slot - 1
      } else {
        val time =
          sourceTimeOfSlot(
            Duration.ZERO,
            lead,
            steadySpeedSteps(speed, Duration.INFINITE),
            slot.toLong(),
            FrameRate.of(FIXTURE_FRAME_RATE),
            Duration.ZERO,
          )
        checkNotNull(nearestSourceFrame(samples, time))
      }
    }
  }
}

internal fun onHeldSurface(
  case: Case,
  routes: Media3RoutePicker = contractRoutes(),
  tunePlayer: CompositionPlayer.Builder.() -> Unit = {},
  body: suspend CoroutineScope.(HeldRig) -> Unit,
) =
  onHeldSurfaceOf(case, { source, effects -> case.edit(source, effects) }, routes, tunePlayer = tunePlayer, body = body)

internal fun onHeldSurfaceOf(
  case: Case,
  editOf: (MediaSource, List<Brightness>) -> Composition,
  routes: Media3RoutePicker = contractRoutes(),
  sourceOf: suspend () -> MediaSource = { case.source() },
  tunePlayer: CompositionPlayer.Builder.() -> Unit = {},
  body: suspend CoroutineScope.(HeldRig) -> Unit,
) = runTest(timeout = TIMEOUT) {
  withContext(Dispatchers.Default) {
    val source = sourceOf()
    val edit = editOf(source, emptyList())
    ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
      var host: SurfaceHostActivity? = null
      scenario.onActivity { activity -> host = activity }
      val activity = withClue("the host activity never started") { host.shouldNotBeNull() }
      withClue("the host window produced no surface") { activity.awaitSurface().shouldBeTrue() }
      activity.resizeSurface(WIDE.width, WIDE.height)
      awaitOrFail("the view to take its shape") { activity.surfaceView.width == WIDE.width }

      val player = contractFilmstrip(routes, tunePlayer) { playerBackend() }.preview(edit)
      val events = CopyOnWriteArrayList<PlaybackEvent>()
      val collector = launch { player.events.collect { events += it } }
      try {
        body(HeldRig(activity.surfaceView, player, events, case, edit) { effects -> editOf(source, effects) })
      } finally {
        collector.cancel()
        player.close()
      }
    }
  }
}

internal class HeldRig(
  val view: SurfaceView,
  val player: VideoPlayer,
  internal val events: List<PlaybackEvent>,
  case: Case,
  internal val edit: Composition,
  internal val editWith: (List<Brightness>) -> Composition,
) {
  internal val frames = case.frames()

  private val leadSlots: Int =
    if (case.lead == Duration.ZERO) -1 else outputSlotOf(case.lead, FrameRate.of(FIXTURE_FRAME_RATE)).toInt()

  fun brighter(): Composition = editWith(listOf(Brightness(BRIGHTER)))

  val engine
    get() = withClue("no engine") { (player.engine() as? Media3PlayerEngine).shouldNotBeNull() }
  internal val seeksCompleted: Int get() = events.count { it is PlaybackEvent.SeekCompleted }

  fun slotTime(slot: Int): Duration = outputSlotTime(slot.toLong(), FrameRate.of(FIXTURE_FRAME_RATE))

  suspend fun nearestSlotOf(slot: Int): Int {
    val resolved =
      Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes())
        .plan(edit, PreviewQualityPolicy.Full, ExportSpec())
        .shouldBeInstanceOf<PlanResult.Ready<Media3PreviewPlan>>()
        .plan.resolved
    val landing =
      resolved.nearestSeekLanding(
        slotTime(slot),
        Duration.INFINITE,
      ) { source, ask -> source.syncNeighbours(ask) }
    return outputSlotOf(landing.time, FrameRate.of(FIXTURE_FRAME_RATE)).toInt()
  }

  suspend fun scrubAndShow(slot: Int) {
    val lands = nearestSlotOf(slot)
    val seeks = seeksCompleted
    player.seekTo(slotTime(slot), SeekAccuracy.Exact)
    awaitOrFail("the scrub to slot $slot to land") { seeksCompleted > seeks }
    settle(lands)
    shouldShow(lands)
  }

  fun repeatSlot(): Int = (FIRST_SLOT + 1..frames.lastIndex).first { frames[it] == frames[it - 1] }

  fun firstSlot(): Int = repeatSlot() - 1

  fun lastSlot(): Int = frames.lastIndex

  var attachment: Cancellable? = null
    private set

  suspend fun ready() {
    if (player.state.value.status == PlaybackStatus.Ready && events.any { it is PlaybackEvent.FirstFrameRendered }) {
      return
    }
    attachment = player.attachPreviewSurface(view)
    awaitOrFail("the preview to become ready") { player.state.value.status == PlaybackStatus.Ready }
    player.play()
    awaitOrFail("the composition to render") { events.any { it is PlaybackEvent.FirstFrameRendered } }
    player.pause()
    delay(SETTLE)
  }

  suspend fun reattach(whileDetached: () -> Unit = {}) {
    attachment?.cancel()
    delay(SETTLE)
    whileDetached()
    attachment = player.attachPreviewSurface(view)
    if (!view.awaitDrawn(FIXTURE_FRAME)) fail("the surface handed back drew nothing in $DRAW_BUDGET")
    delay(SETTLE)
  }

  suspend fun settle(slot: Int) {
    awaitOrFail("the playhead to reach slot $slot, which reads ${player.currentPosition()}") {
      outputSlotOf(player.currentPosition(), FrameRate.of(FIXTURE_FRAME_RATE)) == slot.toLong() &&
        !player.state.value.isStalled
    }
    delay(SETTLE)
  }

  suspend fun playThenPause(past: Int): Int {
    playFromStart()
    pausedAfter(past)
    return reportedSlot()
  }

  suspend fun playPast(past: Int) {
    playFromStart()
    awaitOrFail("the playhead to pass slot $past, which reads ${player.currentPosition()}") {
      player.currentPosition() >= slotTime(past)
    }
  }

  private suspend fun playFromStart() {
    ready()
    player.seekTo(Duration.ZERO, SeekAccuracy.Exact)
    awaitOrFail("the seek back to the start") { player.currentPosition() == Duration.ZERO }
    delay(SETTLE)
    player.play()
  }

  suspend fun pausedAfter(past: Int) {
    awaitOrFail("the playhead to pass slot $past, which reads ${player.currentPosition()}") {
      player.currentPosition() >= slotTime(past)
    }
    player.pause()
    delay(SETTLE)
  }

  fun reportedSlot(): Int = outputSlotOf(player.currentPosition(), FrameRate.of(FIXTURE_FRAME_RATE)).toInt()

  suspend fun seekAndShow(slot: Int) {
    ready()
    seekAndSettle(slot)
    shouldShow(slot)
  }

  suspend fun seekAndSettle(
    slot: Int,
    accuracy: SeekAccuracy = SeekAccuracy.Exact,
  ) {
    val seeks = seeksCompleted
    player.seekTo(slotTime(slot), accuracy)
    awaitOrFail("the seek to slot $slot to land") { seeksCompleted > seeks }
    settle(slot)
  }

  suspend fun stepAndShow(
    slot: Int,
    forward: Boolean = true,
  ) {
    player.stepFrames(if (forward) 1 else -1)
    settle(slot)
    shouldShow(slot)
  }

  @OptIn(InternalFilmstripApi::class)
  suspend fun redrawnShows(
    slot: Int,
    of: Composition,
  ) {
    val before = player.frameRevision().first()
    engine.awaitComposition(of).shouldBeInstanceOf<SetCompositionResult.Success>()
    awaitOrFail("the engine to report the frame it redrew") { player.frameRevision().first() > before }
    delay(SETTLE)
    shouldShow(slot, of)
  }

  fun holdOf(slot: Int): IntRange {
    var first = slot
    while (first > 0 && frames[first - 1] == frames[slot]) first--
    var last = slot
    while (last < frames.lastIndex && frames[last + 1] == frames[slot]) last++
    return first..last
  }

  suspend fun picturesPlayingUntilPast(
    from: Int,
    past: Int,
  ): PlayedPictures {
    val hold = holdOf(from)
    val held = hold.map { cachedExport(it) }
    val drawnPast = mutableListOf<TestFrame>()
    val played =
      picturesSeen { seen ->
        val playedNanos = SystemClock.elapsedRealtimeNanos()
        player.play()
        awaitOrFail(
          "the playhead to pass slot $past, which reads ${player.currentPosition()}, and the surface to draw a " +
            "slot after the hold $hold",
        ) {
          val pictures = synchronized(seen) { seen.toList() }
          pictures.drop(drawnPast.size).forEach { drawnPast += it }
          player.currentPosition() >= slotTime(past) &&
            drawnPast.any { picture -> held.all { compareFrames(it, picture).psnrDb < MIN_PSNR_DB } }
        }
        player.pause()
        delay(SETTLE)
        playedNanos
      }
    return played
  }

  suspend fun picturesDuring(block: suspend () -> Unit): List<TestFrame> =
    picturesSeen {
      block()
      null
    }.pictures

  private suspend fun picturesSeen(block: suspend (seen: List<TestFrame>) -> Long?): PlayedPictures =
    coroutineScope {
      val seen = mutableListOf<TestFrame>()
      val stamps = mutableListOf<Long>()
      val log = engine.frameLog
      log.start()
      val standing = view.copyPixels(FIXTURE_FRAME)

      suspend fun note() {
        val asked = SystemClock.elapsedRealtimeNanos()
        val frame = view.copyPixelsIfDrawn(FIXTURE_FRAME) ?: return
        synchronized(seen) {
          if (seen.lastOrNull()?.pixels?.contentEquals(frame.pixels) != true) {
            seen += frame
            stamps += asked
          }
        }
      }
      val sampler =
        launch(Dispatchers.Default) {
          while (isActive) note()
        }
      val playedNanos =
        try {
          block(seen)
        } finally {
          sampler.cancelAndJoin()
        }
      note()
      val handed = log.stop()
      val opensOnStanding = seen.firstOrNull()?.pixels?.contentEquals(standing.pixels) == true
      val listed = if (opensOnStanding) 1 else 0
      PlayedPictures(
        pictures = seen.drop(listed),
        standing = standing,
        opensOnStanding = opensOnStanding,
        copiedNanos = stamps.drop(listed),
        playedNanos = playedNanos,
        handed = handed,
      )
    }

  private val exports = mutableMapOf<Int, TestFrame>()

  suspend fun cachedExport(slot: Int): TestFrame = exports.getOrPut(slot) { exportAt(slot) }

  suspend fun nearestOffset(slot: Int): Int {
    val shown = view.copyPixels(FIXTURE_FRAME)
    return (-2..2).maxBy { compareFrames(exportAt((slot + it).coerceAtLeast(0)), shown).psnrDb }
  }

  suspend fun exportAt(
    slot: Int,
    of: Composition = edit,
  ) = androidExportFrame(of, slotTime(slot))

  suspend fun shouldShow(
    slot: Int,
    of: Composition = edit,
  ) {
    val expected = exportAt(slot, of)
    val shown = view.copyPixels(FIXTURE_FRAME)
    val nearby =
      (-2..2).filter { slot + it in frames.indices }.map { offset ->
        offset to compareFrames(exportAt(slot + offset, of), shown).psnrDb
      }
    val cuts = listOfNotNull(leadSlots.toLong().takeIf { it > 0 })
    val (minPsnr, minSsim) = surfaceFloorsAt(slot.toLong(), cuts, MIN_PSNR_DB, MIN_SSIM)
    try {
      assertFramesSimilar(expected, shown, minPsnr, minSsim, "the surface does not show slot $slot")
    } catch (failed: AssertionError) {
      throw AssertionError(
        "${failed.message}. PSNR against the export at each slot offset from it: $nearby. ${lateDraw(
          expected,
          minPsnr,
        )}",
      )
    }
    withClue("the surface is nearest slot ${slot + nearby.maxBy { it.second }.first}, not slot $slot: $nearby") {
      nearby.maxBy { it.second }.first shouldBe 0
    }
  }

  private suspend fun lateDraw(
    expected: TestFrame,
    minPsnr: Double,
  ): String {
    val start = TimeSource.Monotonic.markNow()
    while (start.elapsedNow() < LATE_DRAW_WINDOW) {
      delay(LATE_DRAW_POLL)
      if (compareFrames(expected, view.copyPixels(FIXTURE_FRAME)).psnrDb >= minPsnr) {
        return "The surface showed it ${start.elapsedNow()} later."
      }
    }
    return "The surface still did not show it $LATE_DRAW_WINDOW later."
  }

  suspend fun framesHandedPlayingToTheEnd(): HandedFrames {
    ready()
    val log = engine.frameLog
    log.start()
    player.play()
    awaitOrFail("the preview to run to its end") { player.state.value.status == PlaybackStatus.Ended }
    delay(SETTLE)
    return log.stop()
  }

  fun slotOf(frame: HandedFrame): Int =
    outputSlotOf(frame.presentationTimeUs.microseconds, FrameRate.of(FIXTURE_FRAME_RATE)).toInt()
}

internal val TIMEOUT: Duration = 8.minutes
internal val SETTLE: Duration = 700.milliseconds

private val LATE_DRAW_WINDOW: Duration = 3000.milliseconds
private val LATE_DRAW_POLL: Duration = 100.milliseconds
internal const val FIRST_SLOT = 8
internal const val HOLD_PAST = 4
internal const val STEPS = 3
internal const val SLOWER_RATE = 24
internal val LEAD: Duration = 500.milliseconds
internal const val SOURCE_FRAMES = 60
internal const val BRIGHTER = 0.3f
internal val WIDE = Size(960, 540)
internal const val MIN_PSNR_DB = 32.0

internal const val MIN_SSIM = 0.975

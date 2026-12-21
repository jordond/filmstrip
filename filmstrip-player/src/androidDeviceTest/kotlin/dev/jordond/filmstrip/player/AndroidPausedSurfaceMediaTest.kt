package dev.jordond.filmstrip.player

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.media3.transformer.CompositionPlayer
import androidx.test.core.app.ActivityScenario
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.surfaceRepresents
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.test.compareFrames
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AndroidPausedSurfaceMediaTest {
  @Test
  fun aSurfaceHiddenAndShownUnderAPausedPlayerShowsTheSlotItHeld() =
    onSurface(androidPannedClipComposition()) { rig ->
      rig.showPausedAt(PANNED_SLOT)
      val seeks = rig.seeksCompleted

      rig.activity.hideSurface()
      awaitOrFail("the surface to be destroyed") { !rig.view.holder.surface.isValid }
      rig.activity.showSurface()
      awaitOrFail("the view to be given a surface again") { rig.view.holder.surface.isValid }
      delay(SETTLE)

      rig.shouldShowTheHeldSlot(seeks)
    }

  @Test
  fun aSurfaceDetachedAndHandedBackUnderAPausedPlayerShowsTheSlotItHeld() =
    onSurface(androidPannedClipComposition()) { rig ->
      rig.showPausedAt(PANNED_SLOT)
      val seeks = rig.seeksCompleted

      rig.handBack()

      rig.shouldShowTheHeldSlot(seeks)
    }

  @Test
  fun aSurfaceDetachedAndHandedBackUnderAPausedSlowedClipShowsTheSlotItHeld() =
    onSurface(slowedPannedComposition()) { rig ->
      rig.showPausedAt(SLOWED_SLOT)
      val seeks = rig.seeksCompleted

      rig.handBack()

      rig.shouldShow(SLOWED_SLOT)
      withClue("a seek nobody asked for was reported") { rig.seeksCompleted shouldBe seeks }
    }

  @Test
  fun aBufferPinnedToAnotherSizeUnderAPausedPlayerShowsTheSlotItHeld() =
    onSurface(androidPannedClipComposition()) { rig ->
      rig.showPausedAt(PANNED_SLOT)
      val seeks = rig.seeksCompleted
      val represented = rig.engine.surfaceRepresents

      rig.activity.resizeBuffer(FIXTURE_FRAME.width / HALVED, FIXTURE_FRAME.height / HALVED)
      awaitOrFail("the resized surface to be seeked back") { rig.engine.surfaceRepresents > represented }
      delay(SETTLE)

      rig.shouldShowTheHeldSlot(seeks)
    }

  @Test
  fun aSeekInFlightAsTheSurfaceGoesLandsOnceOnTheSurfaceThatComesBack() =
    onSurface(androidPannedClipComposition()) { rig ->
      rig.showPausedAt(PANNED_SLOT)
      val seeks = rig.seeksCompleted

      rig.player.seekTo(LATER_SLOT, SeekAccuracy.Exact)
      rig.activity.hideSurface()
      awaitOrFail("the surface to be destroyed") { !rig.view.holder.surface.isValid }
      rig.activity.showSurface()
      awaitOrFail("the view to be given a surface again") { rig.view.holder.surface.isValid }
      awaitOrFail("the seek to land") { rig.seeksCompleted > seeks }
      awaitOrFail("the seek to stop buffering") { !rig.player.state.value.isStalled }
      delay(SETTLE)

      rig.shouldShow(LATER_SLOT)
      withClue("the one seek was reported more than once") { rig.seeksCompleted shouldBe seeks + 1 }
    }

  @Test
  fun aSurfaceHiddenAndShownUnderAPreviewThatRanToItsEndShowsTheLastSlot() =
    onSurface(androidPannedClipComposition()) { rig ->
      rig.showPausedAt(PANNED_SLOT)
      val length =
        rig.player.state.value.duration
          .shouldNotBeNull()
      val last =
        outputSlotTime(outputSlotOf(length, FrameRate.of(FIXTURE_FRAME_RATE)) - 1, FrameRate.of(FIXTURE_FRAME_RATE))
      val exported = androidExportFrame(androidPannedClipComposition(), last)
      val seeks = rig.seeksCompleted
      rig.player.seekTo(length - RUN_IN, SeekAccuracy.Exact)
      awaitOrFail("the seek near the end to land") { rig.seeksCompleted > seeks }
      val endings = rig.endings
      val statuses = CopyOnWriteArrayList<PlaybackStatus>()
      rig.player.play()
      awaitOrFail("the preview to run to its end") { rig.player.state.value.status == PlaybackStatus.Ended }
      val watch = launch { rig.player.state.collect { statuses += it.status } }

      rig.shouldShowEventually(exported, "the ended preview does not show the last slot")

      rig.activity.hideSurface()
      awaitOrFail("the surface to be destroyed") { !rig.view.holder.surface.isValid }
      rig.activity.showSurface()
      awaitOrFail("the view to be given a surface again") { rig.view.holder.surface.isValid }

      rig.shouldShowEventually(exported, "the surface does not show the last slot")
      delay(SETTLE)
      watch.cancel()
      withClue("the preview left its end: $statuses") { statuses.all { it == PlaybackStatus.Ended } shouldBe true }
      withClue("the end was reported more than once") { rig.endings shouldBe endings + 1 }
      withClue("the preview stopped saying it had ended") {
        rig.player.state.value.status shouldBe PlaybackStatus.Ended
      }
    }

  private suspend fun SurfaceRig.shouldShowEventually(
    expected: TestFrame,
    message: String,
  ) {
    var shown = view.copyPixelsIfDrawn(FIXTURE_FRAME)
    withTimeoutOrNull(DRAW_BUDGET) {
      while (shown?.let { expected.looksLike(it) } != true) {
        delay(SETTLE)
        shown = view.copyPixelsIfDrawn(FIXTURE_FRAME)
      }
    }
    assertFramesSimilar(expected, shown ?: fail("$message, the surface drew nothing"), MIN_PSNR_DB, MIN_SSIM, message)
  }

  private fun TestFrame.looksLike(shown: TestFrame): Boolean {
    val comparison = compareFrames(this, shown)
    return comparison.psnrDb >= MIN_PSNR_DB && comparison.ssim >= MIN_SSIM
  }

  @Test
  fun aSeekToTheSlotsBeforeAClipsEndShowsThem() =
    onSurface(androidPannedClipComposition()) { rig ->
      rig.showPausedAt(PANNED_SLOT)
      val length =
        rig.player.state.value.duration
          .shouldNotBeNull()
      val last = outputSlotOf(length, FrameRate.of(FIXTURE_FRAME_RATE)) - 1

      for (back in SLOTS_BEFORE_LAST) {
        val at = outputSlotTime(last - back, FrameRate.of(FIXTURE_FRAME_RATE))
        val seeks = rig.seeksCompleted
        rig.player.seekTo(at, SeekAccuracy.Exact)
        awaitOrFail("the seek to $at to land") { rig.seeksCompleted > seeks }
        awaitOrFail("the seek to stop buffering") { !rig.player.state.value.isStalled }
        delay(SETTLE)

        rig.shouldShow(at)
      }
    }

  private suspend fun SurfaceRig.shouldShowTheHeldSlot(seeksBefore: Int) {
    shouldShow(PANNED_SLOT)
    withClue("a seek nobody asked for was reported") { seeksCompleted shouldBe seeksBefore }
  }

  private suspend fun SurfaceRig.shouldShow(slotTime: Duration) {
    val held = androidExportFrame(composition, slotTime)
    val after = androidExportFrame(composition, slotTime + FIXTURE_FRAME_STEP)
    assertFramesDiffer(held, after, MIN_PSNR_DB, MIN_SSIM, "the slot exports like the one after it")

    val shown = view.copyPixels(FIXTURE_FRAME)
    assertFramesSimilar(held, shown, MIN_PSNR_DB, MIN_SSIM, "the surface does not show the slot the playhead is on")
    assertFramesDiffer(after, shown, MIN_PSNR_DB, MIN_SSIM, "the surface shows the slot after the playhead's")
    withClue("the playhead is off the slot") {
      outputSlotOf(player.currentPosition(), FrameRate.of(FIXTURE_FRAME_RATE)) shouldBe
        outputSlotOf(slotTime, FrameRate.of(FIXTURE_FRAME_RATE))
    }
  }

  private fun onSurface(
    composition: Composition,
    body: suspend CoroutineScope.(SurfaceRig) -> Unit,
  ) = runTest(timeout = TIMEOUT) {
    withContext(Dispatchers.Default) {
      ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
        var host: SurfaceHostActivity? = null
        scenario.onActivity { activity -> host = activity }
        val activity = withClue("the host activity never started") { host.shouldNotBeNull() }
        withClue("the host window produced no surface") { activity.awaitSurface().shouldBeTrue() }
        activity.resizeSurface(WIDE.width, WIDE.height)
        awaitOrFail("the view to take its shape") { activity.surfaceView.width == WIDE.width }

        val player = contractFilmstrip { playerBackend() }.preview(composition)
        val events = CopyOnWriteArrayList<PlaybackEvent>()
        val collector = launch { player.events.collect { events += it } }
        try {
          body(SurfaceRig(activity, player, events, composition))
        } finally {
          collector.cancel()
          player.close()
        }
      }
    }
  }

  private class SurfaceRig(
    val activity: SurfaceHostActivity,
    val player: VideoPlayer,
    private val events: List<PlaybackEvent>,
    val composition: Composition,
  ) {
    private var attachment: Cancellable? = null

    val view: SurfaceView get() = activity.surfaceView
    val seeksCompleted: Int get() = events.count { it is PlaybackEvent.SeekCompleted }
    val endings: Int get() = events.count { it is PlaybackEvent.Ended }
    val engine: Media3PlayerEngine
      get() = withClue("no engine") { (player.engine() as? Media3PlayerEngine).shouldNotBeNull() }

    suspend fun showPausedAt(at: Duration) {
      attachment = player.attachPreviewSurface(view)
      awaitOrFail("the preview to become ready") { player.state.value.status == PlaybackStatus.Ready }
      player.play()
      awaitOrFail("the composition to render") { events.any { it is PlaybackEvent.FirstFrameRendered } }
      player.pause()
      val seeks = seeksCompleted
      player.seekTo(at, SeekAccuracy.Exact)
      awaitOrFail("the seek to $at to land") { seeksCompleted > seeks }
      awaitOrFail("the seek to stop buffering") { !player.state.value.isStalled }
      delay(SETTLE)
    }

    suspend fun handBack() {
      attachment?.cancel()
      delay(SETTLE)
      attachment = player.attachPreviewSurface(view)
      if (!view.awaitDrawn(FIXTURE_FRAME)) fail("the surface handed back drew nothing in $DRAW_BUDGET")
      delay(SETTLE)
    }
  }

  private fun slowedPannedComposition(): Composition =
    Composition(
      listOf(
        Track(
          listOf(
            Clip(
              androidFixtureClip(),
              TimeRange.of(Duration.ZERO, CLIP_LENGTH),
              effects = listOf(FIXTURE_PAN),
              speed = ClipSpeed.Constant(SLOWED),
            ),
          ),
        ),
      ),
    )

  private companion object {
    val TIMEOUT: Duration = 5.minutes

    val SETTLE: Duration = 700.milliseconds

    val PANNED_SLOT: Duration =
      outputSlotTime(
        outputSlotOf(PANNED_CLIP_START + MID_GOP_POSITION, FrameRate.of(FIXTURE_FRAME_RATE)) + 1,
        FrameRate.of(FIXTURE_FRAME_RATE),
      )

    const val SLOWED = 0.5

    val SLOWED_SLOT: Duration =
      outputSlotTime(
        outputSlotOf(MID_GOP_POSITION / SLOWED, FrameRate.of(FIXTURE_FRAME_RATE)) + 1,
        FrameRate.of(FIXTURE_FRAME_RATE),
      )

    val LATER_SLOT: Duration = PANNED_SLOT + FIXTURE_FRAME_STEP * LATER_FRAMES
    const val LATER_FRAMES = 6

    val SLOTS_BEFORE_LAST = listOf(2, 1)

    val RUN_IN: Duration = 400.milliseconds

    val WIDE = Size(960, 540)
    const val HALVED = 2

    const val MIN_PSNR_DB = 32.0
    const val MIN_SSIM = 0.975
  }
}

internal val DRAW_BUDGET: Duration = 10.seconds

private val DRAW_POLL: Duration = 100.milliseconds

internal suspend fun SurfaceView.awaitDrawn(size: Size): Boolean =
  withTimeoutOrNull(DRAW_BUDGET) {
    while (copyPixelsIfDrawn(size) == null) delay(DRAW_POLL)
    true
  } ?: false

internal suspend fun SurfaceView.copyPixels(size: Size): TestFrame =
  copyPixelsIfDrawn(size) ?: fail("PixelCopy off the surface answered ${PixelCopy.ERROR_SOURCE_NO_DATA}")

internal suspend fun SurfaceView.copyPixelsIfDrawn(size: Size): TestFrame? {
  val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
  val status =
    suspendCancellableCoroutine { continuation ->
      PixelCopy.request(this, bitmap, { result -> continuation.resume(result) }, Handler(Looper.getMainLooper()))
    }
  if (status == PixelCopy.ERROR_SOURCE_NO_DATA) return null
  if (status != PixelCopy.SUCCESS) fail("PixelCopy off the surface answered $status")
  return bitmap.toTestFrame()
}

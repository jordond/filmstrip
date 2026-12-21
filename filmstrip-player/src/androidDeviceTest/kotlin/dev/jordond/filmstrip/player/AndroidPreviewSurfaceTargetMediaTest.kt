package dev.jordond.filmstrip.player

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.os.Build
import android.view.Surface
import android.view.SurfaceView
import androidx.test.core.app.ActivityScenario
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.route.FRAME_PROCESSOR_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_SURFACE_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.SURFACE_CLEAR_TIMEOUT
import dev.jordond.filmstrip.player.internal.SurfaceTarget
import dev.jordond.filmstrip.player.internal.surfaceApplications
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.test.compareFrames
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class AndroidPreviewSurfaceTargetMediaTest {
  @Test
  fun aRawSurfaceShowsTheSlotTheSeekLandedOnAndCancelsTwice() =
    runTest(timeout = TIMEOUT) {
      val baseline = previewBaseline(PANNED_SLOT)
      withHost(androidPannedClipComposition()) { activity, player, events ->
        activity.shapeAs(FIXTURE_FRAME)
        val handle = player.attachPreviewSurface(activity.surfaceView.holder.surface, FIXTURE_FRAME)
        player.showPausedAt(PANNED_SLOT, events)

        activity.surfaceView.shouldShow(baseline, "the raw surface does not show the slot the playhead is on")

        handle.cancel()
        engine(player).surfaces.attached.shouldBeNull()
        handle.cancel()
      }
    }

  @Test
  fun aRawSurfaceAttachedAgainAtANewSizeRendersTheSameSlotThere() =
    runTest(timeout = TIMEOUT) {
      val baseline = previewBaseline(PANNED_SLOT)
      withHost(androidPannedClipComposition()) { activity, player, events ->
        activity.shapeAs(FIXTURE_FRAME)
        val surface = activity.surfaceView.holder.surface
        player.attachPreviewSurface(surface, FIXTURE_FRAME)
        player.showPausedAt(PANNED_SLOT, events)

        val engine = engine(player)
        val applied = engine.surfaceApplications
        activity.shapeAs(RESIZED)
        val handle = player.attachPreviewSurface(surface, RESIZED)
        awaitOrFail("the new size to reach the player") { engine.surfaceApplications > applied }
        withClue("the size that reached the player") {
          engine.surfaces.attached
            .shouldBeInstanceOf<SurfaceTarget>()
            .size shouldBe RESIZED
        }
        delay(SETTLE)

        val shown = activity.surfaceView.copyPixels(FIXTURE_FRAME)
        assertFramesSimilar(
          expected = baseline.held,
          actual = shown,
          minPsnrDb = MIN_PSNR_DB,
          minSsim = MIN_SSIM,
          message = "the raw surface does not show the slot at the new size",
        )
        events.none { it is PlaybackEvent.Failed }.shouldBeTrue()

        handle.cancel()
      }
    }

  @Test
  fun theHandleOfAReplacedAttachmentLeavesTheNewOneDrawing() =
    runTest(timeout = TIMEOUT) {
      val baseline = previewBaseline(PANNED_SLOT + FIXTURE_FRAME_STEP)
      withHost(androidPannedClipComposition()) { activity, player, events ->
        activity.shapeAs(FIXTURE_FRAME)
        val surface = activity.surfaceView.holder.surface
        val stale = player.attachPreviewSurface(surface, FIXTURE_FRAME)
        player.showPausedAt(PANNED_SLOT, events)
        val engine = engine(player)
        val applied = engine.surfaceApplications
        val current = player.attachPreviewSurface(surface, FIXTURE_FRAME)
        awaitOrFail("the second attachment to reach the player") { engine.surfaceApplications > applied }

        stale.cancel()

        engine.surfaces.attached.shouldNotBeNull()
        val seeks = events.count { it is PlaybackEvent.SeekCompleted }
        player.seekTo(PANNED_SLOT + FIXTURE_FRAME_STEP, SeekAccuracy.Exact)
        awaitOrFail("the seek to land") { events.count { it is PlaybackEvent.SeekCompleted } > seeks }
        delay(SETTLE)
        activity.surfaceView.shouldShow(baseline, "the replaced attachment's cancel stopped drawing")

        current.cancel()
        engine.surfaces.attached.shouldBeNull()
      }
    }

  @Test
  fun aSurfaceReplacedByAnotherStopsDrawingAtOnce() =
    runTest(timeout = TIMEOUT) {
      val baseline = previewBaseline(PANNED_SLOT)
      withHost(androidPannedClipComposition()) { activity, player, events ->
        activity.shapeAs(FIXTURE_FRAME)
        val first = player.attachPreviewSurface(activity.surfaceView.holder.surface, FIXTURE_FRAME)
        player.showPausedAt(PANNED_SLOT, events)
        val texture = SurfaceTexture(0)
        val other = Surface(texture)
        val engine = engine(player)
        val applied = engine.surfaceApplications

        val second = player.attachPreviewSurface(other, FIXTURE_FRAME)
        awaitOrFail("the second surface to reach the player") { engine.surfaceApplications > applied }
        first.cancel()
        val seeks = events.count { it is PlaybackEvent.SeekCompleted }
        player.seekTo(PANNED_SLOT + FIXTURE_FRAME_STEP, SeekAccuracy.Exact)
        awaitOrFail("the seek to land") { events.count { it is PlaybackEvent.SeekCompleted } > seeks }
        delay(SETTLE)

        engine.surfaces.attached
          .shouldBeInstanceOf<SurfaceTarget>()
          .surface shouldBe other
        activity.surfaceView.copyPixelsIfDrawn(FIXTURE_FRAME)?.let { left ->
          withClue("the replaced surface was still drawn into") {
            (compareFrames(baseline.held, left).psnrDb > compareFrames(baseline.other, left).psnrDb).shouldBeTrue()
          }
        }

        second.cancel()
        engine.surfaces.attached.shouldBeNull()
        other.release()
        texture.release()
      }
    }

  @Test
  fun cancellingOnTheMainThreadLetsGoWithinTheBound() =
    runTest(timeout = TIMEOUT) {
      withHost(androidPannedClipComposition()) { activity, player, events ->
        activity.shapeAs(FIXTURE_FRAME)
        val handle = player.attachPreviewSurface(activity.surfaceView.holder.surface, FIXTURE_FRAME)
        player.showPausedAt(PANNED_SLOT, events)
        val engine = engine(player)

        val took =
          suspendCancellableCoroutine { done ->
            activity.runOnUiThread {
              val started = TimeSource.Monotonic.markNow()
              handle.cancel()
              done.resume(started.elapsedNow())
            }
          }

        engine.surfaces.attached.shouldBeNull()
        withClue("the main thread waited $took for the cancel") { (took < SURFACE_CLEAR_TIMEOUT).shouldBeTrue() }
      }
    }

  @Test
  fun aRawSurfaceFrameCanBeReadBackAndMatchesThePreview() =
    runTest(timeout = TIMEOUT) {
      val baseline = previewBaseline(PANNED_SLOT)
      withHost(androidPannedClipComposition()) { activity, player, events ->
        activity.shapeAs(FIXTURE_FRAME)
        player.attachPreviewSurface(activity.surfaceView.holder.surface, FIXTURE_FRAME)
        player.showPausedAt(PANNED_SLOT, events)
        val target = engine(player).surfaces.attached.shouldBeInstanceOf<SurfaceTarget>()

        val frame = suspendCancellableCoroutine { found -> target.capture { found.resume(it) } }

        val read = withClue("the surface of a SurfaceView gave no frame to PixelCopy") { frame.shouldNotBeNull() }
        assertFramesSimilar(
          expected = baseline.held,
          actual = read.toTestFrame(),
          minPsnrDb = MIN_PSNR_DB,
          minSsim = MIN_SSIM,
          message = "the frame read back off the raw surface is not the slot the playhead is on",
        )
      }
    }

  @Test
  fun aRawSurfaceOverATextureAnswersTheReadbackWithoutFailing() =
    runTest(timeout = TIMEOUT) {
      withHost { _, player, _ ->
        val texture = SurfaceTexture(0)
        texture.setDefaultBufferSize(FIXTURE_FRAME.width, FIXTURE_FRAME.height)
        val other = Surface(texture)
        val handle = player.attachPreviewSurface(other, FIXTURE_FRAME)
        player.awaitReady()
        val target = engine(player).surfaces.attached.shouldBeInstanceOf<SurfaceTarget>()

        val frame = suspendCancellableCoroutine<Bitmap?> { found -> target.capture { found.resume(it) } }

        withClue("a surface that is not a SurfaceView's may give no frame, or one with nothing on it") {
          frame?.let { (it.width to it.height) shouldBe (FIXTURE_FRAME.width to FIXTURE_FRAME.height) }
        }
        handle.cancel()
        other.release()
        texture.release()
      }
    }

  @Test
  fun aPlanOfTwoPicturesIsRefusedOnARawSurface() =
    runTest(timeout = TIMEOUT) {
      withHost(routes = Media3RoutePicker.Device) { activity, player, _ ->
        val handle = player.attachPreviewSurface(activity.surfaceView.holder.surface, COMPOSITION)
        player.awaitReady()

        val refused = player.setComposition(layered()).shouldBeInstanceOf<SetCompositionResult.Failure>()

        val limit =
          if (Build.VERSION.SDK_INT <
            FRAME_PROCESSOR_MIN_SDK
          ) {
            MEDIA3_ONE_VIDEO_INPUT
          } else {
            MEDIA3_SURFACE_ONE_VIDEO_INPUT
          }
        refused.error.message shouldContain limit
        handle.cancel()
      }
    }

  private fun engine(player: VideoPlayer): Media3PlayerEngine =
    withClue("no engine") { (player.engine() as? Media3PlayerEngine).shouldNotBeNull() }

  private suspend fun SurfaceHostActivity.shapeAs(size: Size) {
    resizeSurface(WIDE.width, WIDE.height)
    awaitOrFail("the view to take its shape") { surfaceView.width == WIDE.width }
    resizeBuffer(size.width, size.height)
    awaitOrFail("the buffer to take its size") { surfaceView.holder.surfaceFrame.width() == size.width }
  }

  private suspend fun VideoPlayer.showPausedAt(
    at: Duration,
    events: List<PlaybackEvent>,
  ) {
    awaitReady()
    play()
    awaitOrFail("a first frame to reach the surface") { events.count { it is PlaybackEvent.FirstFrameRendered } == 1 }
    pause()
    val seeks = events.count { it is PlaybackEvent.SeekCompleted }
    seekTo(at, SeekAccuracy.Exact)
    awaitOrFail("the seek to land") { events.count { it is PlaybackEvent.SeekCompleted } > seeks }
    awaitOrFail("the seek to stop buffering") { !state.value.isStalled }
    delay(SETTLE)
  }

  private class Baseline(
    val held: TestFrame,
    val other: TestFrame,
  )

  private suspend fun previewBaseline(slot: Duration): Baseline {
    val neighbour = if (slot == PANNED_SLOT) slot + FIXTURE_FRAME_STEP else slot - FIXTURE_FRAME_STEP
    val held = previewFrame(slot)
    val other = previewFrame(neighbour)
    assertFramesDiffer(held, other, MIN_PSNR_DB, MIN_SSIM, "the neighbouring slot previews like the one shown")
    return Baseline(held, other)
  }

  private suspend fun previewFrame(slot: Duration): TestFrame {
    var frame: TestFrame? = null
    withHost(androidPannedClipComposition()) { activity, player, events ->
      activity.shapeAs(FIXTURE_FRAME)
      player.attachPreviewSurface(activity.surfaceView)
      player.showPausedAt(slot, events)
      frame = activity.surfaceView.copyPixels(FIXTURE_FRAME)
    }
    return withClue("nothing was copied off the preview") { frame.shouldNotBeNull() }
  }

  private suspend fun SurfaceView.shouldShow(
    baseline: Baseline,
    message: String,
  ) {
    val shown = copyPixels(FIXTURE_FRAME)
    assertFramesSimilar(baseline.held, shown, MIN_PSNR_DB, MIN_SSIM, message)
    withClue("$message, it is nearer the neighbouring slot") {
      (compareFrames(baseline.held, shown).psnrDb > compareFrames(baseline.other, shown).psnrDb).shouldBeTrue()
    }
  }

  private suspend fun withHost(
    composition: Composition = androidFixtureComposition(),
    routes: Media3RoutePicker = contractRoutes(),
    body: suspend (SurfaceHostActivity, VideoPlayer, List<PlaybackEvent>) -> Unit,
  ) = withContext(Dispatchers.Default) {
    ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
      var host: SurfaceHostActivity? = null
      scenario.onActivity { activity -> host = activity }
      val activity = withClue("the host activity never started") { host.shouldNotBeNull() }
      withClue("the host window produced no surface") { activity.awaitSurface().shouldBeTrue() }

      val player = contractFilmstrip(routes) { playerBackend() }.preview(composition)
      val events = mutableListOf<PlaybackEvent>()
      val collector = launch { player.events.collect { events += it } }
      try {
        body(activity, player, events)
      } finally {
        collector.cancel()
        player.close()
      }
    }
  }

  private fun layered() =
    compositionOf {
      clip(androidFixtureClip()) { trim(Duration.ZERO, PRIMARY_LENGTH) }
      track {
        start(LAYER_START)
        placement(NormalizedRect(0.55f, 0.1f, 0.95f, 0.4f), 1f)
        clip(androidFixtureClip()) { trim(Duration.ZERO, LAYER_LENGTH) }
      }
    }

  private suspend fun VideoPlayer.awaitReady() =
    awaitOrFail("the preview to become ready") { state.value.status == PlaybackStatus.Ready }

  private suspend fun awaitOrFail(
    description: String,
    condition: () -> Boolean,
  ) {
    val met =
      withTimeoutOrNull(BUDGET) {
        while (!condition()) delay(POLL)
        true
      }
    if (met != true) fail("Timed out after $BUDGET waiting for $description.")
  }

  private companion object {
    val TIMEOUT: Duration = 3.minutes
    val BUDGET: Duration = 30.seconds
    val POLL: Duration = 20.milliseconds
    val SETTLE: Duration = 500.milliseconds
    val COMPOSITION = Size(640, 360)
    val RESIZED = Size(320, 180)
    val WIDE = Size(960, 540)
    const val MIN_PSNR_DB = 32.0
    const val MIN_SSIM = 0.975
    val PANNED_SLOT: Duration =
      outputSlotTime(
        outputSlotOf(PANNED_CLIP_START + MID_GOP_POSITION, FrameRate.of(FIXTURE_FRAME_RATE)) + 1,
        FrameRate.of(FIXTURE_FRAME_RATE),
      )
    val PRIMARY_LENGTH = 1_500.milliseconds
    val LAYER_START = 1.seconds
    val LAYER_LENGTH = 500.milliseconds
  }
}

package dev.jordond.filmstrip.player

import android.graphics.Bitmap
import android.view.TextureView
import androidx.test.core.app.ActivityScenario
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.internal.SDR_SURFACE_MAPS_HDR
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.test.assumeDecodesTenBitHevc
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AndroidTextureSurfaceMediaTest {
  private val context = contractContext()

  @Test
  fun attachingATextureRendersAFirstFrameAndDetachingLeavesThePlayerReleasable() =
    onTexture(androidFixtureComposition()) { rig ->
      val handle = rig.player.attachPreviewSurface(rig.view)
      rig.player.awaitReady()
      rig.player.play()
      awaitOrFail("a first frame to reach the texture") { rig.firstFrames == 1 }
      withClue("an SDR edit has nothing for the texture to tone map") {
        rig.player.previewInfo.value.fidelity shouldNotContain SDR_SURFACE_MAPS_HDR
      }

      handle.cancel()
      handle.cancel()
    }

  @Test
  fun rebuildingTheGraphReportsAnotherFirstFrame() =
    onTexture(androidFixtureComposition()) { rig ->
      rig.player.attachPreviewSurface(rig.view)
      rig.player.awaitReady()
      rig.player.play()
      awaitOrFail("the first composition to render") { rig.firstFrames == 1 }

      val trimmed = Composition(listOf(Track(listOf(Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, SHORTER))))))
      val reloaded =
        withTimeoutOrNull(BUDGET) { rig.player.setComposition(trimmed, playWhenReady = true) }
          ?: fail("The rebuild never settled within $BUDGET.")
      reloaded.shouldBeInstanceOf<SetCompositionResult.Success>()

      awaitOrFail("the rebuilt composition to render") { rig.firstFrames == 2 }
    }

  @Test
  fun aTextureTakenUpAgainRendersAndSaysSo() =
    onTexture(androidFixtureComposition()) { rig ->
      val handle = rig.player.attachPreviewSurface(rig.view)
      rig.player.awaitReady()
      rig.player.play()
      awaitOrFail("the first frame to reach the texture") { rig.firstFrames == 1 }
      rig.player.pause()
      handle.cancel()

      rig.player.attachPreviewSurface(rig.view)
      rig.player.play()
      awaitOrFail("the texture taken up again to render") { rig.firstFrames == 2 }
    }

  @Test
  fun aTextureDestroyedAndMadeAgainUnderAPausedPlayerShowsTheSlotItHeld() =
    onTexture(androidPannedClipComposition()) { rig ->
      val composition = androidPannedClipComposition()
      val held = androidExportFrame(composition, PANNED_SLOT)
      val after = androidExportFrame(composition, PANNED_SLOT + FIXTURE_FRAME_STEP)
      rig.showPausedAt(PANNED_SLOT)
      val seeks = rig.seeksCompleted

      rig.activity.removeTexture()
      awaitOrFail("the texture to be destroyed") { !rig.view.isAvailable }
      rig.activity.restoreTexture()
      awaitOrFail("the view to be given a texture again") { rig.view.isAvailable }
      delay(SETTLE)

      val shown = rig.view.read(FIXTURE_FRAME)
      assertFramesSimilar(held, shown, SEEK_MIN_PSNR_DB, SEEK_MIN_SSIM, "the new texture does not show the held slot")
      assertFramesDiffer(after, shown, SEEK_MIN_PSNR_DB, SEEK_MIN_SSIM, "the new texture shows the slot after")
      withClue("the playhead moved off the slot it held") {
        outputSlotOf(rig.player.currentPosition(), FrameRate.of(FIXTURE_FRAME_RATE)) shouldBe
          outputSlotOf(PANNED_SLOT, FrameRate.of(FIXTURE_FRAME_RATE))
      }
      withClue("a seek nobody asked for was reported") { rig.seeksCompleted shouldBe seeks }
    }

  @Test
  fun aTextureResizedUnderAPausedPlayerStillShowsTheFrame() =
    onTexture(androidPannedClipComposition()) { rig ->
      rig.showPausedAt(PANNED_SLOT)
      val before = rig.view.read(FIXTURE_FRAME)

      rig.activity.resizeTexture(TALL.width, TALL.height)
      awaitOrFail("the view to take its second shape") { rig.view.width == TALL.width }
      delay(SETTLE)

      assertFramesSimilar(
        before,
        rig.view.read(FIXTURE_FRAME),
        MIN_PSNR_DB,
        MIN_SSIM,
        "the resized texture shows another frame",
      )
    }

  @Test
  fun theStillASwapHoldsIsTheFrameOnTheTexture() =
    onTexture(androidPannedClipComposition()) { rig ->
      rig.showPausedAt(PANNED_SLOT)
      val before = rig.view.read(WIDE)
      val stills = CopyOnWriteArrayList<Bitmap>()
      val handle = withContext(Dispatchers.Main) { rig.player.observePreviewStill { still -> still?.let(stills::add) } }

      try {
        val turned = androidFixtureComposition(listOf(Rotate(QUARTER)))
        withTimeoutOrNull(BUDGET) { rig.player.setComposition(turned) }
          ?: fail("The swap never settled within $BUDGET.")
        awaitOrFail("the swap to hold a still") { stills.isNotEmpty() }

        val still = stills.first()
        withClue("the still is the size of the view") { Size(still.width, still.height) shouldBe WIDE }
        assertFramesSimilar(
          before,
          still.toTestFrame(),
          MIN_PSNR_DB,
          MIN_SSIM,
          "the still is not the frame that was showing",
        )
      } finally {
        withContext(Dispatchers.Main) { handle.cancel() }
      }
    }

  @Test
  fun aPausedSeekShowsItsSlotAndWhatASurfaceViewShowsThere() =
    runTest(timeout = TIMEOUT) {
      realTime {
        val composition = androidPannedClipComposition()
        val landing = PANNED_SLOT
        val slot = outputSlotOf(landing, FrameRate.of(FIXTURE_FRAME_RATE))
        val exported = androidExportFrame(composition, landing)
        val before = androidExportFrame(composition, outputSlotTime(slot - 1, FrameRate.of(FIXTURE_FRAME_RATE)))
        assertFramesDiffer(exported, before, SEEK_MIN_PSNR_DB, SEEK_MIN_SSIM, "slot $slot exports like the one before")

        var onTexture: TestFrame? = null
        withTexture(composition) { rig ->
          rig.showPausedAt(landing)
          onTexture = rig.view.read(FIXTURE_FRAME)
        }
        val onSurface = surfaceViewAfterSeek(composition, landing)
        val shown = onTexture.shouldNotBeNull()

        assertFramesSimilar(
          exported,
          shown,
          SEEK_MIN_PSNR_DB,
          SEEK_MIN_SSIM,
          "a seek to slot $slot showed another frame",
        )
        assertFramesSimilar(
          onSurface,
          shown,
          MIN_PSNR_DB,
          MIN_SSIM,
          "the texture and the SurfaceView show different frames",
        )
      }
    }

  @Test
  fun anHdrEditOnATextureShowsTheFrameAToneMappedExportWrites() =
    runTest(timeout = TIMEOUT) {
      realTime {
        assumeDecodesTenBitHevc()
        val composition = Composition(listOf(Track(listOf(Clip(androidFixture(HDR_CLIP))))))
        val exported = androidToneMappedExportFrame(composition, HDR_PROBE)

        withTexture(composition) { rig ->
          rig.showPausedAt(HDR_PROBE)

          rig.player.previewInfo.value.fidelity shouldContain SDR_SURFACE_MAPS_HDR
          assertFramesSimilar(
            exported,
            rig.view.read(exported.size),
            SEEK_MIN_PSNR_DB,
            SEEK_MIN_SSIM,
            "the texture does not show the tone mapped frame",
          )
        }
      }
    }

  private suspend fun CoroutineScope.surfaceViewAfterSeek(
    composition: Composition,
    at: Duration,
  ): TestFrame {
    var captured: TestFrame? = null
    ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
      var host: SurfaceHostActivity? = null
      scenario.onActivity { activity -> host = activity }
      val activity = withClue("the host activity never started") { host.shouldNotBeNull() }
      withClue("the host window produced no surface") { activity.awaitSurface().shouldBeTrue() }
      activity.resizeSurface(WIDE.width, WIDE.height)
      awaitOrFail("the view to take its shape") { activity.surfaceView.width == WIDE.width }

      val player = Filmstrip(context) { playerBackend() }.preview(composition)
      val events = CopyOnWriteArrayList<PlaybackEvent>()
      val collector = launch { player.events.collect { events += it } }
      try {
        player.attachPreviewSurface(activity.surfaceView)
        player.awaitReady()
        player.play()
        awaitOrFail("the composition to render") { events.any { it is PlaybackEvent.FirstFrameRendered } }
        player.pause()
        player.seekTo(at, SeekAccuracy.Exact)
        awaitOrFail("the seek to $at to land") { events.any { it is PlaybackEvent.SeekCompleted } }
        delay(SETTLE)
        captured = activity.surfaceView.copyPixels(FIXTURE_FRAME)
      } finally {
        collector.cancel()
        player.close()
      }
    }
    return captured.shouldNotBeNull()
  }

  private suspend fun TextureView.read(size: Size): TestFrame {
    val bitmap: Bitmap? = withContext(Dispatchers.Main) { getBitmap(size.width, size.height) }
    return bitmap?.toTestFrame() ?: fail("the texture had nothing to read")
  }

  private fun onTexture(
    composition: Composition,
    body: suspend CoroutineScope.(TextureRig) -> Unit,
  ) = runTest(timeout = TIMEOUT) { realTime { withTexture(composition, body) } }

  private suspend fun CoroutineScope.withTexture(
    composition: Composition,
    body: suspend CoroutineScope.(TextureRig) -> Unit,
  ) {
    ActivityScenario.launch(TextureHostActivity::class.java).use { scenario ->
      var host: TextureHostActivity? = null
      scenario.onActivity { activity -> host = activity }
      val activity = withClue("the host activity never started") { host.shouldNotBeNull() }
      activity.resizeTexture(WIDE.width, WIDE.height)
      awaitOrFail("the view to take its shape and a texture") {
        activity.textureView.isAvailable && activity.textureView.width == WIDE.width
      }

      val player = Filmstrip(context) { playerBackend() }.preview(composition)
      val events = CopyOnWriteArrayList<PlaybackEvent>()
      val collector = launch { player.events.collect { events += it } }
      try {
        body(TextureRig(activity, player, events))
      } finally {
        collector.cancel()
        player.close()
      }
    }
  }

  private class TextureRig(
    val activity: TextureHostActivity,
    val player: VideoPlayer,
    private val events: List<PlaybackEvent>,
  ) {
    val view: TextureView get() = activity.textureView
    val firstFrames: Int get() = events.count { it is PlaybackEvent.FirstFrameRendered }
    val seeksCompleted: Int get() = events.count { it is PlaybackEvent.SeekCompleted }

    suspend fun showPausedAt(at: Duration) {
      player.attachPreviewSurface(view)
      player.awaitReady()
      player.play()
      awaitOrFail("the composition to render") { firstFrames == 1 }
      player.pause()
      val seeks = events.count { it is PlaybackEvent.SeekCompleted }
      player.seekTo(at, SeekAccuracy.Exact)
      awaitOrFail("the seek to $at to land") { events.count { it is PlaybackEvent.SeekCompleted } > seeks }
      delay(SETTLE)
    }
  }

  private suspend fun realTime(body: suspend CoroutineScope.() -> Unit) = withContext(Dispatchers.Default) { body() }

  private companion object {
    val TIMEOUT: Duration = 5.minutes
    val BUDGET: Duration = 30.seconds
    val SHORTER: Duration = 900.milliseconds

    val SETTLE: Duration = 700.milliseconds

    val PANNED_SLOT: Duration =
      outputSlotTime(
        outputSlotOf(PANNED_CLIP_START + MID_GOP_POSITION, FrameRate.of(FIXTURE_FRAME_RATE)) + 1,
        FrameRate.of(FIXTURE_FRAME_RATE),
      )
    const val QUARTER = 90

    const val HDR_CLIP = "android_export_hdr.mp4"
    val HDR_PROBE: Duration = 500.milliseconds

    val WIDE = Size(960, 540)
    val TALL = Size(540, 960)

    const val MIN_PSNR_DB = 35.0
    const val MIN_SSIM = 0.97

    const val SEEK_MIN_PSNR_DB = 32.0
    const val SEEK_MIN_SSIM = 0.975
  }
}

private suspend fun VideoPlayer.awaitReady() =
  awaitOrFail("the preview to become ready") { state.value.status == PlaybackStatus.Ready }

package dev.jordond.filmstrip.player

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.test.core.app.ActivityScenario
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.player.contract.ClipParityBackend
import dev.jordond.filmstrip.player.contract.LayerParityContractTest
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailSource
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.transform.internal.encode.keyFrameIntervalOf
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.resume
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class AndroidLayerParityMediaTest : LayerParityContractTest(AndroidLayerParity) {
  @BeforeTest
  fun needsTheRoute() {
    assumeTwoClipsMix()
  }

  @Test
  fun aThumbnailInsideALayerAndOneBeforeItEqualTheExport() =
    contractTest { scope ->
      val edit = layered(HALF)
      val source =
        Media3ThumbnailSource(
          scope = scope,
          context = contractContext(),
          planner = Media3ThumbnailPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
        )

      val frames =
        listOf(BEFORE_LAYER, INSIDE_LAYER).map { at ->
          val thumbnail = source.awaitThumbnail(ThumbnailRequest(edit, at, FIXTURE_FRAME.height, REVISION, true))
          try {
            val frame = thumbnail.frame()
            assertFramesSimilar(
              comparedPart(exportFrame(edit, thumbnail.presentationTime)),
              comparedPart(frame),
              minPsnrDb,
              minSsimAt(outputSlotOf(thumbnail.presentationTime, frameRate)),
              "the thumbnail at $at",
            )
            frame
          } finally {
            thumbnail.image.close()
          }
        }
      assertFramesDiffer(frames.first(), frames.last(), message = "the thumbnail drew no layer")
    }

  @Test
  fun aPausedOpacitySwapRedrawsTheScreenWithNoRebuild() =
    runTest(timeout = TIMEOUT) {
      withContext(Dispatchers.Default) {
        ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
          var host: SurfaceHostActivity? = null
          scenario.onActivity { host = it }
          val activity = withClue("the host activity never started") { host.shouldNotBeNull() }
          withClue("the host window produced no surface") { activity.awaitSurface().shouldBeTrue() }
          activity.resizeSurface(FIXTURE_FRAME.width, FIXTURE_FRAME.height)
          awaitOrFail("the view to take its shape") { activity.surfaceView.width == FIXTURE_FRAME.width }
          val routes = Media3RoutePicker.TwoInputOnly
          val player = contractFilmstrip(routes) { playerBackend() }.preview(layered(HALF))
          val events = CopyOnWriteArrayList<PlaybackEvent>()
          val collector = launch { player.events.collect { events += it } }
          try {
            player.attachPreviewSurface(activity.surfaceView)
            awaitOrFail("the preview to become ready") { player.state.value.status == PlaybackStatus.Ready }
            player.play()
            awaitOrFail("the composition to render") { events.any { it is PlaybackEvent.FirstFrameRendered } }
            player.pause()
            val landed = events.count { it is PlaybackEvent.SeekCompleted }
            player.seekTo(INSIDE_LAYER, SeekAccuracy.Exact)
            awaitOrFail("the seek to land") { events.count { it is PlaybackEvent.SeekCompleted } > landed }
            delay(SETTLE)

            val engine = withClue("no engine") { (player.engine() as? Media3PlayerEngine).shouldNotBeNull() }
            val loads = engine.platformLoads
            var shown = activity.surfaceView.layerPart()
            listOf(0f, HALF, THREE_QUARTERS).forEach { opacity ->
              val before = player.frameRevision().first()
              player.setComposition(layered(opacity))
              awaitOrFail("the opacity $opacity to be drawn") { player.frameRevision().first() > before }
              delay(SETTLE)

              val drawn = activity.surfaceView.layerPart()
              val read =
                engine.readback
                  .awaitFrame(INSIDE_LAYER)
                  .asTestFrame()
                  .layerPart()
              assertFramesDiffer(shown, drawn, message = "the screen kept the last opacity after $opacity")
              assertFramesSimilar(read, drawn, minPsnrDb, minSsim, "the screen and the readback at opacity $opacity")
              player.state.value.status shouldBe PlaybackStatus.Ready
              player.state.value.isPlaying shouldBe false
              shown = drawn
            }
            engine.platformLoads shouldBe loads
          } finally {
            collector.cancel()
            player.close()
          }
        }
      }
    }

  private suspend fun SurfaceView.layerPart(): TestFrame {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val status =
      suspendCancellableCoroutine { continuation ->
        PixelCopy.request(this, bitmap, { continuation.resume(it) }, Handler(Looper.getMainLooper()))
      }
    if (status != PixelCopy.SUCCESS) fail("PixelCopy of the preview surface failed with $status")
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    val rgba = ByteArray(pixels.size * CHANNELS)
    pixels.forEachIndexed { index, color ->
      rgba[index * CHANNELS] = (color shr RED_SHIFT).toByte()
      rgba[index * CHANNELS + 1] = (color shr GREEN_SHIFT).toByte()
      rgba[index * CHANNELS + 2] = color.toByte()
      rgba[index * CHANNELS + 3] = OPAQUE
    }
    return TestFrame(rgba, Size(bitmap.width, bitmap.height)).also { bitmap.recycle() }.layerPart()
  }

  private fun TestFrame.layerPart(): TestFrame {
    val left = ((RECT.left + INSET) * size.width).toInt()
    val right = ((RECT.right - INSET) * size.width).toInt()
    val top = ((RECT.top + INSET) * size.height).toInt()
    val bottom = ((RECT.bottom - INSET) * size.height).toInt()
    val width = right - left
    val part = ByteArray(width * (bottom - top) * CHANNELS)
    for (y in top until bottom) {
      pixels.copyInto(
        part,
        (y - top) * width * CHANNELS,
        (y * size.width + left) * CHANNELS,
        (y * size.width + right) * CHANNELS,
      )
    }
    return comparedPart(TestFrame(part, Size(width, bottom - top)))
  }

  private suspend fun Media3ThumbnailSource.awaitThumbnail(request: ThumbnailRequest): FrameResult.Success =
    suspendCancellableCoroutine { continuation ->
      val handle: Cancellable =
        requestThumbnail(request) { result ->
          if (!continuation.isActive) return@requestThumbnail
          when (result) {
            is FrameResult.Success -> continuation.resume(result)
            is FrameResult.Failure -> continuation.resume(fail("the thumbnail failed: ${result.error.message}"))
          }
        }
      continuation.invokeOnCancellation { handle.cancel() }
    }

  private fun FrameResult.Success.frame(): TestFrame =
    TestFrame(image.toRgba8888(), Size(image.widthPx, image.heightPx))

  private companion object {
    const val REVISION = 11L
    const val INSET = 0.05f
    const val CHANNELS = 4
    const val RED_SHIFT = 16
    const val GREEN_SHIFT = 8
    const val OPAQUE = 0xFF.toByte()
    val SETTLE = 700.milliseconds
    val TIMEOUT = 4.minutes
  }
}

private object AndroidLayerParity : ClipParityBackend by AndroidClipParity {
  private val keyFrameSlot: Long get() = keyFrameIntervalOf(ExportSpec(), AndroidClipParity.frameRate).toLong()

  override fun minSsimAt(slot: Long): Double =
    when (slot) {
      PLAIN_CLIP_DIP_SLOT -> {
        minOf(AndroidClipParity.minSsimAt(slot), PLAIN_CLIP_DIP_MIN_SSIM)
      }
      in keyFrameSlot - SLOTS_BEFORE_KEY_FRAME..keyFrameSlot + SLOTS_AFTER_KEY_FRAME -> {
        minOf(AndroidClipParity.minSsimAt(slot), ENCODER_KEY_FRAME_MIN_SSIM)
      }
      else -> {
        AndroidClipParity.minSsimAt(slot)
      }
    }
}

private const val PLAIN_CLIP_DIP_SLOT = 15L
private const val PLAIN_CLIP_DIP_MIN_SSIM = 0.97
private const val SLOTS_BEFORE_KEY_FRAME = 1L
private const val SLOTS_AFTER_KEY_FRAME = 4L
private const val ENCODER_KEY_FRAME_MIN_SSIM = 0.96

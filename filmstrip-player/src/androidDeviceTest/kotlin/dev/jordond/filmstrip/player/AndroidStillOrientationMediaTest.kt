package dev.jordond.filmstrip.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailSource
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.writeAtomically
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.fail

class AndroidStillOrientationMediaTest {
  @Test
  fun aPhotoThumbnailKeepsItsTopAtTheTopAndItsStartAtTheStart() =
    contractTest { scope ->
      val source: ThumbnailSource =
        Media3ThumbnailSource(
          scope = scope,
          context = contractContext(),
          planner = Media3ThumbnailPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
        )
      val request =
        ThumbnailRequest(quarteredComposition(), PROBE, FIXTURE_FRAME.height, REVISION, precise = true)
      val thumbnail = source.awaitThumbnail(request)

      try {
        val frame = TestFrame(thumbnail.image.toRgba8888(), Size(thumbnail.image.widthPx, thumbnail.image.heightPx))
        frame.size shouldBe FIXTURE_FRAME
        frame.assertQuartersUpright()
      } finally {
        thumbnail.image.close()
      }
    }

  @Test
  fun aPhotoPreviewFrameKeepsItsTopAtTheTopAndItsStartAtTheStart() =
    contractTest { scope ->
      val engine =
        Media3PlayerEngine(
          parent = scope,
          context = contractContext(),
          planner = Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
          config = PlayerConfig(),
        )
      withEngine(engine) { recorder ->
        engine.awaitComposition(quarteredComposition()).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }

        val frame = engine.readback.awaitFrame(PROBE).asTestFrame()
        frame.size shouldBe FIXTURE_FRAME
        frame.assertQuartersUpright()
      }
    }

  private fun TestFrame.assertQuartersUpright() {
    colorAt(NEAR, NEAR) shouldBeCloseTo TOP_START
    colorAt(FAR, NEAR) shouldBeCloseTo TOP_END
    colorAt(NEAR, FAR) shouldBeCloseTo BOTTOM_START
    colorAt(FAR, FAR) shouldBeCloseTo BOTTOM_END
  }

  private fun quarteredComposition(): Composition =
    Composition(
      tracks =
        listOf(
          Track(listOf(Clip(MediaSource.Image(ImageSource.ofPath(quarteredPhotoFile().path), PHOTO_LENGTH)))),
        ),
    )

  private fun quarteredPhotoFile(): File {
    val file = File(contractContext().cacheDir, PHOTO_NAME)
    if (file.exists()) return file

    val width = FIXTURE_FRAME.width.toFloat()
    val height = FIXTURE_FRAME.height.toFloat()
    val bitmap = Bitmap.createBitmap(FIXTURE_FRAME.width, FIXTURE_FRAME.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint()
    listOf(
      Triple(0f, 0f, TOP_START),
      Triple(width / 2, 0f, TOP_END),
      Triple(0f, height / 2, BOTTOM_START),
      Triple(width / 2, height / 2, BOTTOM_END),
    ).forEach { (left, top, color) ->
      paint.color = Color.rgb(color.first, color.second, color.third)
      canvas.drawRect(left, top, left + width / 2, top + height / 2, paint)
    }
    file.writeAtomically { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
    bitmap.recycle()
    return file
  }

  private companion object {
    const val REVISION = 300L
    const val PHOTO_NAME = "filmstrip-player-quartered-photo.png"
    const val PNG_QUALITY = 100

    val PROBE = PHOTO_LENGTH * PHOTO_FRACTION

    const val NEAR = 0.25f
    const val FAR = 0.75f

    val TOP_START = Triple(0xD0, 0x30, 0x30)
    val TOP_END = Triple(0x30, 0xD0, 0x30)
    val BOTTOM_START = Triple(0x30, 0x30, 0xD0)
    val BOTTOM_END = Triple(0xD0, 0xD0, 0x30)
  }
}

private fun TestFrame.colorAt(
  fx: Float,
  fy: Float,
): Triple<Int, Int, Int> {
  val x = (fx * size.width).toInt().coerceIn(0, size.width - 1)
  val y = (fy * size.height).toInt().coerceIn(0, size.height - 1)
  val offset = (y * size.width + x) * CHANNELS
  return Triple(
    pixels[offset].toInt() and BYTE_MASK,
    pixels[offset + 1].toInt() and BYTE_MASK,
    pixels[offset + 2].toInt() and BYTE_MASK,
  )
}

private suspend fun ThumbnailSource.awaitThumbnail(request: ThumbnailRequest): FrameResult.Success =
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

private const val CHANNELS = 4
private const val BYTE_MASK = 0xFF

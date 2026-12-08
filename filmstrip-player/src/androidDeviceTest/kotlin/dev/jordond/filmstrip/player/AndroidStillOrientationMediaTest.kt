package dev.jordond.filmstrip.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.overlay.stillTargetSize
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.internal.still.androidStillClamp
import dev.jordond.filmstrip.media3.internal.still.deviceStillTexture
import dev.jordond.filmstrip.picture.PictureOrientation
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
import dev.jordond.filmstrip.test.OrientedPictures
import dev.jordond.filmstrip.test.OverlayPixels
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.writeAtomically
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.fail

class AndroidStillOrientationMediaTest {
  @Test
  fun aPhotoThumbnailKeepsItsTopAtTheTopAndItsStartAtTheStartAtEveryExifTag() =
    contractTest { scope ->
      val source: ThumbnailSource =
        Media3ThumbnailSource(
          scope = scope,
          context = contractContext(),
          planner = Media3ThumbnailPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
        )
      for (orientation in PictureOrientation.entries) {
        val request =
          ThumbnailRequest(
            quarteredComposition(orientation),
            PROBE,
            FIXTURE_FRAME.height,
            REVISION + orientation.exif,
            precise = true,
          )
        val thumbnail = source.awaitThumbnail(request)

        try {
          val frame =
            TestFrame(thumbnail.image.toRgba8888(), Size(thumbnail.image.widthPx, thumbnail.image.heightPx))
          withClue("tag ${orientation.exif}") { frame.assertQuartersUpright(orientation) }
        } finally {
          thumbnail.image.close()
        }
      }
    }

  @Test
  fun aPhotoPreviewFrameKeepsItsTopAtTheTopAndItsStartAtTheStartAtEveryExifTag() =
    contractTest { scope ->
      for (orientation in PictureOrientation.entries) {
        val engine =
          Media3PlayerEngine(
            parent = scope,
            context = contractContext(),
            planner = Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
            config = PlayerConfig(),
            keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
          )
        withEngine(engine) { recorder ->
          engine.awaitComposition(quarteredComposition(orientation)).shouldBeInstanceOf<SetCompositionResult.Success>()
          awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }

          val frame = engine.readback.awaitFrame(PROBE).asTestFrame()
          withClue("tag ${orientation.exif}") { frame.assertQuartersUpright(orientation) }
        }
      }
    }

  @Test
  fun aPhotoPastTheDeviceTextureSidePreviewsScaledAndReportsTheClamp() =
    contractTest { scope ->
      val texture = deviceStillTexture()
      val width = texture.side + OVERSIZE
      val wide = OverlayPixels.pngOf(Size(width, WIDE_HEIGHT), OVERSIZE_CODES)
      val engine =
        Media3PlayerEngine(
          parent = scope,
          context = contractContext(),
          planner = Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
          config = PlayerConfig(),
          keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
        )
      withEngine(engine) { recorder ->
        val composition =
          Composition(listOf(Track(listOf(Clip(MediaSource.Image(ImageSource.ofBytes(wide), PHOTO_LENGTH))))))
        engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the preview to report the clamp") {
          recorder.events.any { it is PlaybackEvent.EffectsDegraded }
        }

        val reported =
          recorder.events
            .filterIsInstance<PlaybackEvent.EffectsDegraded>()
            .flatMap { it.adjustments }
            .map { it.message }
        reported shouldBe
          listOf(
            androidStillClamp(
              Size(width, WIDE_HEIGHT),
              stillTargetSize(Size(width, WIDE_HEIGHT), texture.target),
              texture,
            ).message,
          )
      }
    }

  private fun TestFrame.assertQuartersUpright(orientation: PictureOrientation) {
    val shown = orientation.orientedSize(FIXTURE_FRAME)
    for ((fx, fy) in listOf(NEAR to NEAR, FAR to NEAR, NEAR to FAR, FAR to FAR)) {
      val source = orientation.sourceOf((fx * shown.width).toInt(), (fy * shown.height).toInt(), shown)
      val quadrant =
        (if (source.y >= FIXTURE_FRAME.height / 2) 2 else 0) + (if (source.x >= FIXTURE_FRAME.width / 2) 1 else 0)
      withClue("($fx, $fy)") { colorAt(fx, fy) shouldBeCloseTo QUADRANTS[quadrant] }
    }
  }

  private fun quarteredComposition(orientation: PictureOrientation): Composition =
    Composition(
      tracks =
        listOf(
          Track(
            listOf(Clip(MediaSource.Image(ImageSource.ofPath(quarteredPhotoFile(orientation).path), PHOTO_LENGTH))),
          ),
        ),
    )

  private fun quarteredPhotoFile(orientation: PictureOrientation): File {
    val file = File(contractContext().cacheDir, "$PHOTO_NAME-${orientation.exif}.jpg")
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
    val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
    file.writeAtomically { it.write(OrientedPictures.taggedJpeg(jpeg.toByteArray(), orientation.exif)) }
    bitmap.recycle()
    return file
  }

  private companion object {
    const val OVERSIZE = 64
    const val WIDE_HEIGHT = 520
    const val OVERSIZE_CODES = 0xFF3080C0.toInt()
    const val REVISION = 300L
    const val PHOTO_NAME = "filmstrip-player-quartered-photo"
    const val JPEG_QUALITY = 100

    val PROBE = PHOTO_LENGTH * PHOTO_FRACTION

    const val NEAR = 0.25f
    const val FAR = 0.75f

    val TOP_START = Triple(0xD0, 0x30, 0x30)
    val TOP_END = Triple(0x30, 0xD0, 0x30)
    val BOTTOM_START = Triple(0x30, 0x30, 0xD0)
    val BOTTOM_END = Triple(0xD0, 0xD0, 0x30)
    val QUADRANTS = listOf(TOP_START, TOP_END, BOTTOM_START, BOTTOM_END)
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

package dev.jordond.filmstrip.player

import android.graphics.Bitmap
import android.os.Debug
import android.util.Log
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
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
import dev.jordond.filmstrip.test.writeAtomically
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.concurrent.thread
import kotlin.test.Test

class AndroidLargePhotoPreviewMediaTest {
  @Test
  fun aFortyEightMegapixelPhotoPreviewsAndDrawsItsColour() = previewsAndDraws(8000, 6000, "48mp")

  @Test
  fun aPictureOfFourThousandByTwoThousandPixelsPreviewsAndDrawsItsColour() = previewsAndDraws(4160, 2080, "4k")

  private fun previewsAndDraws(
    width: Int,
    height: Int,
    name: String,
  ) = contractTest { scope ->
    val photo = flatJpeg(width, height, name)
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
        Composition(listOf(Track(listOf(Clip(MediaSource.Image(ImageSource.ofPath(photo.path), PHOTO_LENGTH))))))
      val peak = PeakMemory().also { it.start() }
      engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }
      val frame = engine.readback.awaitFrame(PHOTO_LENGTH * PHOTO_FRACTION).asTestFrame()
      peak.stop()

      Log.i("LargePhoto", "preview $name peak ${peak.reading()}")
      val centre = ((frame.size.height / 2) * frame.size.width + frame.size.width / 2) * CHANNELS
      (frame.pixels[centre].toInt() and BYTE) shouldBeInRange (RED - SLACK)..(RED + SLACK)
    }
  }

  private fun flatJpeg(
    width: Int,
    height: Int,
    name: String,
  ): File {
    val file = File(contractContext().cacheDir, "filmstrip-player-large-$name.jpg")
    if (file.exists()) return file
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(0xFF000000.toInt() or (RED shl RED_SHIFT) or (GREEN shl GREEN_SHIFT) or BLUE)
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
    bitmap.recycle()
    file.writeAtomically { it.write(out.toByteArray()) }
    return file
  }

  private class PeakMemory {
    @Volatile private var running = true

    @Volatile private var javaPeak = 0L

    @Volatile private var nativePeak = 0L

    @Volatile private var pssPeak = 0L
    private lateinit var sampler: Thread

    fun start() {
      sampler =
        thread(isDaemon = true) {
          val info = Debug.MemoryInfo()
          while (running) {
            val runtime = Runtime.getRuntime()
            javaPeak = maxOf(javaPeak, runtime.totalMemory() - runtime.freeMemory())
            nativePeak = maxOf(nativePeak, Debug.getNativeHeapAllocatedSize())
            Debug.getMemoryInfo(info)
            pssPeak = maxOf(pssPeak, info.totalPss.toLong() * KB)
            Thread.sleep(SAMPLE_MS)
          }
        }
    }

    fun stop() {
      running = false
      sampler.join()
    }

    fun reading(): String = "java ${javaPeak / MB} MB, native ${nativePeak / MB} MB, pss ${pssPeak / MB} MB"
  }

  private companion object {
    const val JPEG_QUALITY = 90
    const val RED = 200
    const val GREEN = 100
    const val BLUE = 50
    const val SLACK = 12
    const val RED_SHIFT = 16
    const val GREEN_SHIFT = 8
    const val BYTE = 0xFF
    const val CHANNELS = 4
    const val KB = 1024L
    const val MB = 1024L * 1024
    const val SAMPLE_MS = 20L
  }
}

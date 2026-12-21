package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.os.Debug
import android.util.Log
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.overlay.stillSampling
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.still.androidStillClamp
import dev.jordond.filmstrip.media3.internal.still.deviceStillTexture
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AndroidLargePhotoMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aFortyEightMegapixelPhotoExportsAndReportsItsReduction() =
    runTest(timeout = TIMEOUT) {
      val photo = flatJpeg()
      val still = MediaSource.Image(ImageSource.ofBytes(photo), 1.seconds)
      val plan = probe.plan(Composition(listOf(Track(listOf(Clip(still))))), ExportSpec(heightPx = FRAME_HEIGHT))

      val peak = PeakMemory().also { it.start() }
      val finished = probe.finish(plan)
      peak.stop()

      Log.i("LargePhoto", "export peak ${peak.reading()}")
      val texture = deviceStillTexture()
      val stored = Size(WIDTH, HEIGHT)
      val landed = stillSampling(stored, texture.target).target
      finished.adjustments
        .filter { it.kind == AdjustmentKind.EffectApproximated }
        .map { it.message } shouldContain androidStillClamp(stored, landed, texture).message
      peak.javaBytes shouldBeLessThan landed.width.toLong() * landed.height * PEAK_BYTES_PER_TEXEL
      val file = File(finished.output.shouldBeInstanceOf<MediaOutput.File>().path)
      val centre = probe.frame(file, 500.milliseconds).let { it.getPixel(it.width / 2, it.height / 2) }
      ((centre shr RED_SHIFT) and BYTE) shouldBeInRange (RED - SLACK)..(RED + SLACK)
      file.delete()
    }

  private fun flatJpeg(): ByteArray {
    val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(0xFF000000.toInt() or (RED shl RED_SHIFT) or (GREEN shl GREEN_SHIFT) or BLUE)
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
    bitmap.recycle()
    return out.toByteArray()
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

    val javaBytes: Long get() = javaPeak

    fun reading(): String = "java ${javaPeak / MB} MB, native ${nativePeak / MB} MB, pss ${pssPeak / MB} MB"
  }

  private companion object {
    const val PEAK_BYTES_PER_TEXEL = 20L
    const val WIDTH = 8000
    const val HEIGHT = 6000
    const val FRAME_HEIGHT = 720
    const val JPEG_QUALITY = 90
    const val RED = 200
    const val GREEN = 100
    const val BLUE = 50
    const val SLACK = 12
    const val RED_SHIFT = 16
    const val GREEN_SHIFT = 8
    const val BYTE = 0xFF
    const val KB = 1024L
    const val MB = 1024L * 1024
    const val SAMPLE_MS = 20L
  }
}

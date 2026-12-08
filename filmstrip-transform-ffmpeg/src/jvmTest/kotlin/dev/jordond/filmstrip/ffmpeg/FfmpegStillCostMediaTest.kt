package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.StillPictures
import io.kotest.assertions.withClue
import io.kotest.matchers.longs.shouldBeLessThan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class FfmpegStillCostMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `fifty large stills export inside the memory the plan measured`() =
    runTest(timeout = 10.minutes) {
      val proc = File("/proc/self/status")
      assumeTrue("skipped: no ffmpeg on this host", fixture.available())
      assumeTrue("skipped: no /proc/self/status to read resident memory from", proc.isFile)
      val stills = withContext(Dispatchers.Default) { (0 until COUNT).map(::jpeg) }
      val composition = Composition(listOf(Track(stills.map { Clip(StillPictures.source(it, 2.seconds)) })))
      val spec = ExportSpec(heightPx = HEIGHT)
      val output = File.createTempFile("still-cost", ".mp4")
      var peakKb = 0L
      val started = TimeSource.Monotonic.markNow()
      try {
        coroutineScope {
          val sampler =
            launch(Dispatchers.IO) {
              while (true) {
                peakKb = maxOf(peakKb, familyResidentKb())
                delay(SAMPLE.inWholeMilliseconds)
              }
            }
          val plan = fixture.plannedRun(composition, spec)
          fixture.exported(plan, output)
          sampler.cancel()
        }
        val wall = started.elapsedNow()
        println(
          "still cost: $COUNT stills of ${WIDTH}x$HEIGHT_SOURCE, wall $wall, peak ${peakKb / KB_PER_MB} MB resident",
        )
        withClue("peak resident memory of the run and its ffmpeg children, in KB") { peakKb shouldBeLessThan LIMIT_KB }
      } finally {
        output.delete()
      }
    }

  private fun familyResidentKb(): Long {
    val own = ProcessHandle.current()
    return (sequenceOf(own) + own.descendants().toList().asSequence()).sumOf { residentKb(it.pid()) }
  }

  private fun residentKb(pid: Long): Long =
    runCatching {
      File("/proc/$pid/status")
        .readLines()
        .first { it.startsWith("VmRSS:") }
        .filter(Char::isDigit)
        .toLong()
    }.getOrDefault(0L)

  private fun jpeg(index: Int): ByteArray {
    val image = BufferedImage(WIDTH, HEIGHT_SOURCE, BufferedImage.TYPE_INT_RGB)
    val colour = ((index * STEP) shl RED) or (((COUNT - index) * STEP) shl GREEN) or BLUE
    for (y in 0 until HEIGHT_SOURCE) {
      for (x in 0 until WIDTH) image.setRGB(x, y, colour xor ((x xor y) and MASK))
    }
    return ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
  }

  private companion object {
    const val COUNT = 50
    const val WIDTH = 4000
    const val HEIGHT_SOURCE = 3000
    const val HEIGHT = 1080
    const val STEP = 5
    const val RED = 16
    const val GREEN = 8
    const val BLUE = 0x80
    const val MASK = 0x1F
    const val KB_PER_MB = 1024L
    const val LIMIT_KB = 3L * 1024 * 1024
    val SAMPLE = 50.milliseconds
  }
}

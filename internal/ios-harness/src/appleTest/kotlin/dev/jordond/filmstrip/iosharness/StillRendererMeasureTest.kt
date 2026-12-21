package dev.jordond.filmstrip.iosharness

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIColor
import platform.CoreImage.CIImage
import platform.CoreVideo.CVPixelBufferGetBaseAddress
import platform.CoreVideo.CVPixelBufferGetBytesPerRow
import platform.CoreVideo.CVPixelBufferGetHeight
import platform.CoreVideo.CVPixelBufferGetWidth
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelBufferLock_ReadOnly
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.writeToFile
import platform.QuartzCore.CACurrentMediaTime
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class StillRendererMeasureTest {
  @Test
  fun stillModeRendersFromAPausedFrame() {
    val fixtures = environment("FILMSTRIP_FIXTURES")
    assertNotNull(fixtures, "FILMSTRIP_FIXTURES was not set; the test task should provide it")

    val url = NSURL.fileURLWithPath("$fixtures/p1080_30.mp4")
    val reader = SourceFrameReader(url)
    var source = reader.frameAt(seconds = 2.0)
    var diagnostic = reader.diagnostic
    if (source == null) {
      val fallback = SourceFrameReader(url, pixelFormat = null)
      source = fallback.frameAt(seconds = 2.0)
      diagnostic = "requested-format: $diagnostic | decoder-choice: ${fallback.diagnostic}"
    }

    if (source == null && isSimulator()) {
      println(
        "SKIPPED: the iOS simulator could not decode the fixture, so still mode was not " +
          "exercised here. Run macosArm64Test for the mechanism and an iPhone for the numbers. " +
          "Reader says: $diagnostic",
      )
      return
    }

    assertNotNull(
      source,
      "AVPlayerItemVideoOutput produced no pixel buffer, so still mode cannot own the frame on " +
        "iOS. Reader says: $diagnostic",
    )

    val width = CVPixelBufferGetWidth(source).toInt()
    val height = CVPixelBufferGetHeight(source).toInt()
    assertTrue(width > 0 && height > 0, "decoded frame had no dimensions")

    val overlay =
      CIImage
        .imageWithColor(CIColor.colorWithRed(1.0, green = 0.25, blue = 0.5, alpha = 0.85))
        .imageByCroppingToRect(CGRectMake(0.0, 0.0, OVERLAY_SIZE, OVERLAY_SIZE))

    val params = OverlayParams()
    val chain = PreviewChain(overlay)
    val renderer = IosStillRenderer(source, chain)

    val probe = renderer.renderToCGImage(params.placement)
    assertNotNull(probe, "the chain produced no image")

    val target = createPixelBuffer(height, width)
    assertNotNull(target, "could not allocate a render target")

    renderer.redraw(params.placement, target, awaitCompletion = true)
    val coverage = nonZeroFraction(target)
    assertTrue(
      coverage > MIN_COVERAGE,
      "the chain rendered an essentially blank frame ($coverage non-zero), so the timings below " +
        "would measure nothing",
    )

    val rows = mutableListOf<String>()
    listOf(false, true).forEach { awaitCompletion ->
      repeat(WARMUP) { index -> renderer.redraw(placementAt(params, index), target, awaitCompletion) }

      val samplesMs = mutableListOf<Double>()
      repeat(ITERATIONS) { index ->
        val startedAt = CACurrentMediaTime()
        renderer.redraw(placementAt(params, index), target, awaitCompletion)
        samplesMs += (CACurrentMediaTime() - startedAt) * 1000.0
      }

      val sorted = samplesMs.sorted()
      val arm = if (awaitCompletion) "still-completed" else "still-submitted"
      rows +=
        "1\t$arm\t$width\t$height\t${sorted.size}\t${sorted[sorted.size / 2]}\t" +
        "${sorted[(sorted.size * 95) / 100]}\t${sorted.last()}"
      assertTrue(sorted.isNotEmpty(), "no redraw was measured for $arm")
    }

    val host = NSProcessInfo.processInfo.operatingSystemVersionString
    report(
      listOf(
        "# host\t$host",
        "# note\tNot an on-device iPhone measurement. still-submitted returns once Core Image has " +
          "enqueued the work; still-completed also waits for the GPU and pays a readback the " +
          "on-screen path does not.",
        "case\tarm\tsource_w\tsource_h\tsamples\tp50_ms\tp95_ms\tmax_ms",
      ) + rows,
    )
  }

  private fun nonZeroFraction(buffer: platform.CoreVideo.CVPixelBufferRef): Double {
    CVPixelBufferLockBaseAddress(buffer, kCVPixelBufferLock_ReadOnly)
    try {
      val base = CVPixelBufferGetBaseAddress(buffer)?.reinterpret<UByteVar>() ?: return 0.0
      val stride = CVPixelBufferGetBytesPerRow(buffer).toInt()
      val width = CVPixelBufferGetWidth(buffer).toInt()
      val height = CVPixelBufferGetHeight(buffer).toInt()

      var nonZero = 0
      var sampled = 0
      var y = 0
      while (y < height) {
        var x = 0
        while (x < width) {
          val index = y * stride + x * 4
          val b = base[index].toInt()
          val g = base[index + 1].toInt()
          val r = base[index + 2].toInt()
          if (b or g or r != 0) nonZero++
          sampled++
          x += SAMPLE_STEP
        }
        y += SAMPLE_STEP
      }
      return if (sampled == 0) 0.0 else nonZero.toDouble() / sampled
    } finally {
      CVPixelBufferUnlockBaseAddress(buffer, kCVPixelBufferLock_ReadOnly)
    }
  }

  private fun placementAt(
    params: OverlayParams,
    index: Int,
  ): OverlayPlacement {
    params.setPosition(-0.5f + index * 0.002f, 0f, (CACurrentMediaTime() * 1e9).toLong())
    return params.placement
  }

  private fun report(lines: List<String>) {
    val text = lines.joinToString("\n") + "\n"
    println(text)
    environment("FILMSTRIP_RESULTS")?.let { directory ->
      NSString
        .create(string = text)
        .writeToFile(
          "$directory/still-render-apple-host.tsv",
          atomically = true,
          encoding = NSUTF8StringEncoding,
          error = null,
        )
    }
  }

  private fun environment(name: String): String? = NSProcessInfo.processInfo.environment[name] as? String

  private fun isSimulator(): Boolean = environment("SIMULATOR_DEVICE_NAME") != null

  private companion object {
    const val OVERLAY_SIZE = 240.0
    const val WARMUP = 20
    const val ITERATIONS = 200
    const val SAMPLE_STEP = 8
    const val MIN_COVERAGE = 0.05
  }
}

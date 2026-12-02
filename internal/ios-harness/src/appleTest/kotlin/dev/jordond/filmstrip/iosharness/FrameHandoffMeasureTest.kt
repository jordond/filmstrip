package dev.jordond.filmstrip.iosharness

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRelease
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.createCGImage
import platform.CoreVideo.CVPixelBufferCreate
import platform.CoreVideo.CVPixelBufferGetBaseAddress
import platform.CoreVideo.CVPixelBufferGetBytesPerRow
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferRefVar
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.CoreVideo.kCVReturnSuccess
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.writeToFile
import platform.Metal.MTLCreateSystemDefaultDevice
import platform.QuartzCore.CACurrentMediaTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class FrameHandoffMeasureTest {
  @Test
  fun handoffCostIsMeasuredAtBothResolutions() {
    val context =
      MTLCreateSystemDefaultDevice()
        ?.let {
          @Suppress("UNCHECKED_CAST")
          CIContext.contextWithMTLDevice(it as objcnames.protocols.MTLDeviceProtocol)
        }
        ?: CIContext.contextWithOptions(null)

    val rows = mutableListOf("resolution\tarm\tp50_ms\tp95_ms\tmax_ms\tbytes")

    listOf(1920 to 1080, 3840 to 2160).forEach { (width, height) ->
      val buffer = checkNotNull(createFilledBuffer(width, height)) { "CVPixelBufferCreate failed" }
      val source = CIImage.imageWithCVPixelBuffer(buffer)

      val warmup = context.createCGImage(source, fromRect = source.extent)
      CGImageRelease(warmup)

      if (warmup == null && isSimulator()) {
        println(
          "SKIPPED: this simulator could not create a CGImage at ${width}x$height, so the frame " +
            "handoff was not measured here. Run macosArm64Test instead.",
        )
        return@forEach
      }

      val createMs = mutableListOf<Double>()
      val copyMs = mutableListOf<Double>()
      var copiedBytes = 0

      repeat(ITERATIONS) {
        val startCreate = CACurrentMediaTime()
        val cgImage = context.createCGImage(source, fromRect = source.extent)
        createMs += (CACurrentMediaTime() - startCreate) * 1000.0

        assertTrue(cgImage != null, "createCGImage returned null at ${width}x$height")
        assertEquals(width, CGImageGetWidth(cgImage).toInt())
        assertEquals(height, CGImageGetHeight(cgImage).toInt())

        val handoff = HandoffImage(cgImage, source)
        val startCopy = CACurrentMediaTime()
        val bytes = handoff.toRgba8888()
        copyMs += (CACurrentMediaTime() - startCopy) * 1000.0
        copiedBytes = bytes.size

        handoff.close()
      }

      assertEquals(width * height * 4, copiedBytes, "the copy escape must be tightly packed RGBA")

      rows += row("${width}x$height", "createCGImage", createMs, 0)
      rows += row("${width}x$height", "toRgba8888", copyMs, copiedBytes)
    }

    val report = rows.joinToString("\n")
    println(report)

    if (rows.size > 1) writeResults("frame-handoff.tsv", report)
  }

  private fun row(
    resolution: String,
    arm: String,
    samples: List<Double>,
    bytes: Int,
  ): String {
    val sorted = samples.sorted()

    fun percentile(fraction: Double) = sorted[(sorted.size * fraction).toInt().coerceAtMost(sorted.size - 1)]
    return listOf(
      resolution,
      arm,
      format(percentile(0.50)),
      format(percentile(0.95)),
      format(sorted.last()),
      bytes.toString(),
    ).joinToString("\t")
  }

  private fun format(value: Double): String {
    val scaled = (value * 1000.0).toLong()
    return "${scaled / 1000}.${(scaled % 1000).toString().padStart(3, '0')}"
  }

  private fun createFilledBuffer(
    width: Int,
    height: Int,
  ): CVPixelBufferRef? =
    memScoped {
      val holder = alloc<CVPixelBufferRefVar>()
      val status =
        CVPixelBufferCreate(
          allocator = null,
          width = width.toULong(),
          height = height.toULong(),
          pixelFormatType = kCVPixelFormatType_32BGRA,
          pixelBufferAttributes = null,
          pixelBufferOut = holder.ptr,
        )
      if (status != kCVReturnSuccess) return@memScoped null

      val buffer = holder.value ?: return@memScoped null
      CVPixelBufferLockBaseAddress(buffer, 0uL)
      val base = CVPixelBufferGetBaseAddress(buffer)?.reinterpret<UByteVar>()
      val stride = CVPixelBufferGetBytesPerRow(buffer).toInt()
      if (base != null) {
        for (y in 0 until height) {
          val rowStart = y * stride
          for (x in 0 until width step 4) {
            base[rowStart + x] = ((x + y) and 0xFF).toUByte()
          }
        }
      }
      CVPixelBufferUnlockBaseAddress(buffer, 0uL)
      buffer
    }

  private fun writeResults(
    name: String,
    contents: String,
  ) {
    val directory = environment("FILMSTRIP_RESULTS") ?: return
    NSString.create(string = contents).writeToFile(
      path = "$directory/$name",
      atomically = true,
      encoding = NSUTF8StringEncoding,
      error = null,
    )
  }

  private fun environment(name: String): String? = NSProcessInfo.processInfo.environment[name] as? String

  private fun isSimulator(): Boolean = environment("SIMULATOR_DEVICE_NAME") != null

  private companion object {
    const val ITERATIONS = 30
  }
}

package dev.jordond.filmstrip.avfoundation.internal.composition

import dev.jordond.filmstrip.avfoundation.internal.chain.BT709_CODE_SPACE
import dev.jordond.filmstrip.geometry.Size
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.CoreFoundation.CFRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIColor
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreVideo.CVPixelBufferCreate
import platform.CoreVideo.CVPixelBufferGetBaseAddress
import platform.CoreVideo.CVPixelBufferGetBytesPerRow
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferRefVar
import platform.CoreVideo.CVPixelBufferRelease
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.Foundation.CFBridgingRetain
import kotlin.test.Test

@OptIn(ExperimentalForeignApi::class)
class CompositorRenderHardwareTest {
  @Test
  fun `a picture smaller than the frame leaves nothing of the last one around it`() =
    withBuffer { buffer ->
      val context = CIContext()

      context.started(solid(CIColor.whiteColor, SIDE), buffer, FRAME, BT709_CODE_SPACE).awaited()
      buffer.pixelAt(SIDE - 2) shouldContainExactly listOf(255, 255, 255, 255)

      context.started(solid(CIColor.whiteColor, SIDE / 2), buffer, FRAME, BT709_CODE_SPACE).awaited()
      buffer.pixelAt(1) shouldContainExactly listOf(255, 255, 255, 255)
      buffer.pixelAt(SIDE - 2) shouldContainExactly listOf(0, 0, 0, 0)
    }

  private fun solid(
    color: CIColor,
    side: Int,
  ): CIImage =
    CIImage.imageWithColor(color).imageByCroppingToRect(CGRectMake(0.0, 0.0, side.toDouble(), side.toDouble()))

  private fun withBuffer(body: (CVPixelBufferRef) -> Unit) =
    memScoped {
      val out = alloc<CVPixelBufferRefVar>()
      val attributes = CFBridgingRetain(compositorOutputAttributes())
      val status =
        CVPixelBufferCreate(
          null,
          SIDE.toULong(),
          SIDE.toULong(),
          kCVPixelFormatType_32BGRA,
          attributes?.reinterpret(),
          out.ptr,
        )
      status shouldBe 0
      CFRelease(attributes)
      val buffer = out.value.shouldNotBeNull()
      try {
        body(buffer)
      } finally {
        CVPixelBufferRelease(buffer)
      }
    }

  private fun CVPixelBufferRef.pixelAt(at: Int): List<Int> {
    CVPixelBufferLockBaseAddress(this, READ_ONLY)
    try {
      val bytes = CVPixelBufferGetBaseAddress(this).shouldNotBeNull().reinterpret<ByteVar>()
      val offset = (SIDE - 1 - at) * CVPixelBufferGetBytesPerRow(this).toInt() + at * 4
      return List(4) { bytes[offset + it].toInt() and 0xFF }
    } finally {
      CVPixelBufferUnlockBaseAddress(this, READ_ONLY)
    }
  }

  private companion object {
    const val SIDE = 64
    val FRAME = Size(SIDE, SIDE)
    const val READ_ONLY = 1uL
  }
}

package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.color.rgbMatrix
import dev.jordond.filmstrip.color.ycbcrReading
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.DoubleVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGColorCreate
import platform.CoreGraphics.CGColorCreateCopyByMatchingToColorSpace
import platform.CoreGraphics.CGColorGetComponents
import platform.CoreGraphics.CGColorRelease
import platform.CoreGraphics.CGColorRenderingIntent
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRef
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreVideo.CVImageBufferCreateColorSpaceFromAttachments
import platform.CoreVideo.CVPixelBufferGetBaseAddressOfPlane
import platform.CoreVideo.CVPixelBufferGetBytesPerRowOfPlane
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVImageBufferColorPrimariesKey
import platform.CoreVideo.kCVImageBufferColorPrimaries_ITU_R_709_2
import platform.CoreVideo.kCVImageBufferTransferFunctionKey
import platform.CoreVideo.kCVImageBufferTransferFunction_ITU_R_709_2
import platform.CoreVideo.kCVImageBufferYCbCrMatrixKey
import platform.CoreVideo.kCVImageBufferYCbCrMatrix_ITU_R_709_2

@OptIn(ExperimentalForeignApi::class)
public object AppleBufferCodes {
  public fun fromDevice(channels: FloatArray): FloatArray = matched(channels, toBuffer = true)

  public fun toDevice(codes: FloatArray): FloatArray = matched(codes, toBuffer = false)

  public fun videoRangeCodesIn(
    buffer: CVPixelBufferRef,
    left: Int,
    top: Int,
    width: Int,
    height: Int,
  ): FloatArray {
    CVPixelBufferLockBaseAddress(buffer, READ_ONLY)
    try {
      val luma = checkNotNull(CVPixelBufferGetBaseAddressOfPlane(buffer, 0u)?.reinterpret<ByteVar>()) { "no luma" }
      val chroma = checkNotNull(CVPixelBufferGetBaseAddressOfPlane(buffer, 1u)?.reinterpret<ByteVar>()) { "no chroma" }
      val lumaStride = CVPixelBufferGetBytesPerRowOfPlane(buffer, 0u).toInt()
      val chromaStride = CVPixelBufferGetBytesPerRowOfPlane(buffer, 1u).toInt()

      var y = 0f
      var cb = 0f
      var cr = 0f
      for (row in top until top + height) {
        for (column in left until left + width) {
          y += luma[row * lumaStride + column].toInt() and BYTE_MASK
          val pair = (row / 2) * chromaStride + (column / 2) * 2
          cb += chroma[pair].toInt() and BYTE_MASK
          cr += chroma[pair + 1].toInt() and BYTE_MASK
        }
      }

      val area = (width * height).toDouble()
      val rgb = bt709VideoRange.rgb(y / area, cb / area, cr / area)
      return FloatArray(CHANNELS) { (rgb[it] * FULL).toFloat() }
    } finally {
      CVPixelBufferUnlockBaseAddress(buffer, READ_ONLY)
    }
  }

  private fun matched(
    channels: FloatArray,
    toBuffer: Boolean,
  ): FloatArray =
    memScoped {
      val device = CGColorSpaceCreateDeviceRGB()
      val buffer = bt709BufferSpace()
      val (from: CGColorSpaceRef?, to: CGColorSpaceRef?) = if (toBuffer) device to buffer else buffer to device
      val components = allocArray<DoubleVar>(CHANNELS + 1)
      repeat(CHANNELS) { components[it] = channels[it].toDouble() }
      components[CHANNELS] = 1.0
      val color = CGColorCreate(from, components)
      val moved =
        CGColorCreateCopyByMatchingToColorSpace(to, CGColorRenderingIntent.kCGRenderingIntentDefault, color, null)
      try {
        val out = checkNotNull(CGColorGetComponents(moved)) { "could not match a color into the other space" }
        FloatArray(CHANNELS) { out[it].toFloat() }
      } finally {
        CGColorRelease(moved)
        CGColorRelease(color)
        CGColorSpaceRelease(buffer)
        CGColorSpaceRelease(device)
      }
    }

  private fun bt709BufferSpace(): CGColorSpaceRef? {
    val keys = kCFTypeDictionaryKeyCallBacks.ptr
    val values = kCFTypeDictionaryValueCallBacks.ptr
    val tags = CFDictionaryCreateMutable(null, BT709_TAGS, keys, values)
    CFDictionarySetValue(tags, kCVImageBufferColorPrimariesKey, kCVImageBufferColorPrimaries_ITU_R_709_2)
    CFDictionarySetValue(tags, kCVImageBufferTransferFunctionKey, kCVImageBufferTransferFunction_ITU_R_709_2)
    CFDictionarySetValue(tags, kCVImageBufferYCbCrMatrixKey, kCVImageBufferYCbCrMatrix_ITU_R_709_2)
    try {
      return CVImageBufferCreateColorSpaceFromAttachments(tags)
    } finally {
      CFRelease(tags)
    }
  }

  private const val CHANNELS = 3
  private const val BT709_TAGS = 3L
  private const val BYTE_MASK = 0xFF
  private const val FULL = 255f
  private const val READ_ONLY = 1uL
  private const val BT709 = 1
  private const val EIGHT_BITS = 8

  private val bt709VideoRange = checkNotNull(ycbcrReading(BT709, BT709, BT709).rgbMatrix(EIGHT_BITS, fullRange = false))
}

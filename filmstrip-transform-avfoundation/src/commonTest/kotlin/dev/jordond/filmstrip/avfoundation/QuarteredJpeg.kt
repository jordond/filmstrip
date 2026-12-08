package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.test.OrientedPictures
import dev.jordond.filmstrip.test.TestScratch
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.reinterpret
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFURLRef
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCreateWithURL
import platform.ImageIO.CGImageDestinationFinalize
import kotlin.test.fail

internal val QUARTERED_SIZE = Size(96, 64)

@OptIn(ExperimentalForeignApi::class)
internal fun quarteredJpeg(): ByteArray {
  val path = TestScratch.directory + "filmstrip-apple-quartered.jpg"
  val space = CGColorSpaceCreateDeviceRGB() ?: fail("Core Graphics refused a device RGB color space")
  val context =
    CGBitmapContextCreate(
      data = null,
      width = QUARTERED_SIZE.width.toULong(),
      height = QUARTERED_SIZE.height.toULong(),
      bitsPerComponent = 8uL,
      bytesPerRow = 0uL,
      space = space,
      bitmapInfo = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
    ) ?: fail("Core Graphics refused a bitmap context")
  val halfWidth = QUARTERED_SIZE.width / 2.0
  val halfHeight = QUARTERED_SIZE.height / 2.0
  OrientedPictures.QUADRANTS.forEachIndexed { index, argb ->
    CGContextSetRGBFillColor(
      context,
      ((argb shr 16) and 0xFF) / 255.0,
      ((argb shr 8) and 0xFF) / 255.0,
      (argb and 0xFF) / 255.0,
      1.0,
    )
    val left = if (index % 2 == 0) 0.0 else halfWidth
    val top = if (index / 2 == 0) halfHeight else 0.0
    CGContextFillRect(context, CGRectMake(left, top, halfWidth, halfHeight))
  }
  val image = CGBitmapContextCreateImage(context)
  CGContextRelease(context)
  CGColorSpaceRelease(space)
  if (image == null) fail("Core Graphics drew no image for the quartered fixture")
  val url: CFURLRef = CFBridgingRetain(NSURL.fileURLWithPath(path))?.reinterpret() ?: fail("no URL for $path")
  val uti: CFStringRef = CFBridgingRetain("public.jpeg")?.reinterpret() ?: fail("no type identifier")
  try {
    val destination = CGImageDestinationCreateWithURL(url, uti, 1u, null) ?: fail("ImageIO would not write $path")
    try {
      CGImageDestinationAddImage(destination, image, null)
      if (!CGImageDestinationFinalize(destination)) fail("ImageIO would not finalize $path")
    } finally {
      CFRelease(destination)
    }
  } finally {
    CGImageRelease(image)
    CFRelease(uti)
    CFRelease(url)
  }
  return readBytes(path).also { NSFileManager.defaultManager.removeItemAtPath(path, error = null) }
}

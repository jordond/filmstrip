package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.test.TestScratch
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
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
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.create
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCreateWithURL
import platform.ImageIO.CGImageDestinationFinalize
import platform.posix.memcpy
import kotlin.test.fail

@OptIn(ExperimentalForeignApi::class)
internal fun photoFixture(
  name: String,
  size: Size,
  color: Triple<Int, Int, Int>,
): String {
  val tint = "${color.first}-${color.second}-${color.third}"
  val path = "${TestScratch.directory}$name-${size.width}x${size.height}-$tint.png"
  return written(path) { partial -> writePhoto(partial, size, color, color) }
}

@OptIn(ExperimentalForeignApi::class)
internal fun rampPhotoFixture(
  name: String,
  size: Size,
  left: Triple<Int, Int, Int>,
  right: Triple<Int, Int, Int>,
): String {
  val from = "${left.first}-${left.second}-${left.third}"
  val to = "${right.first}-${right.second}-${right.third}"
  val path = "${TestScratch.directory}$name-${size.width}x${size.height}-$from-to-$to.png"
  return written(path) { partial -> writePhoto(partial, size, left, right) }
}

@OptIn(ExperimentalForeignApi::class)
private fun written(
  path: String,
  write: (String) -> Unit,
): String {
  val manager = NSFileManager.defaultManager
  if (manager.fileExistsAtPath(path)) return path

  val partial = "$path.partial"
  manager.removeItemAtPath(partial, error = null)
  write(partial)
  if (!manager.moveItemAtPath(partial, path, null)) fail("the photo fixture could not be moved onto $path")

  return path
}

@OptIn(ExperimentalForeignApi::class)
private fun writePhoto(
  path: String,
  size: Size,
  left: Triple<Int, Int, Int>,
  right: Triple<Int, Int, Int>,
): String {
  val space = CGColorSpaceCreateDeviceRGB() ?: fail("Core Graphics refused a device RGB color space")
  val context =
    CGBitmapContextCreate(
      data = null,
      width = size.width.toULong(),
      height = size.height.toULong(),
      bitsPerComponent = BITS_PER_COMPONENT,
      bytesPerRow = 0uL,
      space = space,
      bitmapInfo = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
    ) ?: fail("Core Graphics refused a ${size.width}x${size.height} bitmap context")

  for (column in 0 until size.width) {
    val share = if (size.width > 1) column.toDouble() / (size.width - 1) else 0.0
    CGContextSetRGBFillColor(
      c = context,
      red = (left.first + (right.first - left.first) * share) / FULL,
      green = (left.second + (right.second - left.second) * share) / FULL,
      blue = (left.third + (right.third - left.third) * share) / FULL,
      alpha = 1.0,
    )
    CGContextFillRect(context, CGRectMake(column.toDouble(), 0.0, 1.0, size.height.toDouble()))
  }

  val image = CGBitmapContextCreateImage(context)
  CGContextRelease(context)
  CGColorSpaceRelease(space)
  if (image == null) fail("Core Graphics drew no image for the photo fixture")

  val url: CFURLRef = CFBridgingRetain(NSURL.fileURLWithPath(path))?.reinterpret() ?: fail("no URL for $path")
  val uti: CFStringRef = CFBridgingRetain(PNG_UTI)?.reinterpret() ?: fail("no type identifier for $PNG_UTI")

  try {
    val destination =
      CGImageDestinationCreateWithURL(url, uti, 1u, null) ?: fail("ImageIO would not write a PNG to $path")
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

  return path
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun readBytes(path: String): ByteArray {
  val data = NSData.create(contentsOfFile = path) ?: fail("nothing to read at $path")
  val size = data.length.toInt()
  val source = data.bytes
  if (size == 0 || source == null) return ByteArray(0)

  val out = ByteArray(size)
  out.usePinned { pinned -> memcpy(pinned.addressOf(0), source, data.length) }
  return out
}

private const val PNG_UTI = "public.png"
private const val BITS_PER_COMPONENT = 8uL
private const val FULL = 255.0

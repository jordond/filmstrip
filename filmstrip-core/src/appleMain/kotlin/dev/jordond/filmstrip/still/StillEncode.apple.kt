package dev.jordond.filmstrip.still

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.PlatformImage
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFMutableDataRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSMutableData
import platform.Foundation.NSURL
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCreateWithData
import platform.ImageIO.CGImageDestinationFinalize
import platform.posix.memcpy

@OptIn(ExperimentalForeignApi::class)
internal actual suspend fun PlatformImage.encode(
  spec: StillSpec,
  size: Size,
): StillBytes =
  withContext(Dispatchers.Default) {
    val source = cgImage() ?: return@withContext StillBytes.Failure(closedFrame())
    val scaled = source.scaledTo(size) ?: return@withContext StillBytes.Failure(noContext(size))

    try {
      encodeImage(scaled, spec, size)
    } finally {
      if (scaled !== source) CGImageRelease(scaled)
    }
  }

@OptIn(ExperimentalForeignApi::class)
internal actual suspend fun writeStill(
  bytes: ByteArray,
  to: MediaSink,
  format: StillFormat,
): StillWrite =
  withContext(Dispatchers.Default) {
    writeStillToFiles(bytes, to, { temporaryStillPath(format) }) { uri ->
      val parsed = NSURL.URLWithString(uri)
      writeStillFileUrl(bytes, uri, if (parsed?.isFileURL() == true) parsed.path else null)
    }
  }

@OptIn(ExperimentalForeignApi::class)
private fun encodeImage(
  image: CGImageRef,
  spec: StillSpec,
  size: Size,
): StillBytes {
  val data = NSMutableData()
  val target =
    CFBridgingRetain(data)?.asData()
      ?: return StillBytes.Failure(FilmstripError.Underlying(null, NO_BUFFER))
  val uti = CFBridgingRetain(spec.format.uti)?.asString()
  val properties = CFBridgingRetain(spec.properties())?.asDictionary()

  try {
    val destination =
      CGImageDestinationCreateWithData(target, uti, 1u, null)
        ?: return StillBytes.Failure(unsupportedStillFormat(spec.format, TARGET))

    try {
      CGImageDestinationAddImage(destination, image, properties)
      if (!CGImageDestinationFinalize(destination)) {
        return StillBytes.Failure(FilmstripError.Underlying(null, NOT_FINALIZED))
      }
    } finally {
      CFRelease(destination)
    }
  } finally {
    properties?.let { CFRelease(it) }
    uti?.let { CFRelease(it) }
    CFRelease(target)
  }

  return StillBytes.Success(data.toByteArray(), size, spec.format)
}

private fun StillSpec.properties(): Map<Any?, Any?> = mapOf(LOSSY_QUALITY_KEY to qualityFraction)

@OptIn(ExperimentalForeignApi::class)
private fun CGImageRef.scaledTo(size: Size): CGImageRef? {
  if (CGImageGetWidth(this).toInt() == size.width && CGImageGetHeight(this).toInt() == size.height) return this

  val space = CGColorSpaceCreateDeviceRGB()
  try {
    val context =
      CGBitmapContextCreate(
        data = null,
        width = size.width.toULong(),
        height = size.height.toULong(),
        bitsPerComponent = BITS_PER_COMPONENT,
        bytesPerRow = 0uL,
        space = space,
        bitmapInfo = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
      ) ?: return null

    return try {
      CGContextDrawImage(context, CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble()), this)
      CGBitmapContextCreateImage(context)
    } finally {
      CGContextRelease(context)
    }
  } finally {
    CGColorSpaceRelease(space)
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSMutableData.toByteArray(): ByteArray {
  val size = length.toInt()
  val source = bytes
  if (size == 0 || source == null) return ByteArray(0)

  val out = ByteArray(size)
  out.usePinned { pinned -> memcpy(pinned.addressOf(0), source, length) }
  return out
}

@OptIn(ExperimentalForeignApi::class)
private fun COpaquePointer.asData(): CFMutableDataRef = reinterpret()

@OptIn(ExperimentalForeignApi::class)
private fun COpaquePointer.asString(): CFStringRef = reinterpret()

@OptIn(ExperimentalForeignApi::class)
private fun COpaquePointer.asDictionary(): CFDictionaryRef = reinterpret()

private val StillFormat.uti: String
  get() =
    when (this) {
      StillFormat.Png -> "public.png"
      StillFormat.Jpeg -> "public.jpeg"
      StillFormat.Webp -> "org.webmproject.webp"
    }

private fun noContext(size: Size) =
  FilmstripError.SourceUnreadable(
    "PlatformImage",
    "Core Graphics refused a bitmap context for a ${size.width}x${size.height} still.",
  )

private const val TARGET = "Apple's ImageIO on this system"

private const val NO_BUFFER = "Core Foundation refused a buffer to encode the still into."

private const val NOT_FINALIZED = "ImageIO opened a destination for the still and then would not finalize it."

private const val LOSSY_QUALITY_KEY = "kCGImageDestinationLossyCompressionQuality"

private const val BITS_PER_COMPONENT = 8uL

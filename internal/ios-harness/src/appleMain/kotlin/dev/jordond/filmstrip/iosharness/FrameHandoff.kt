package dev.jordond.filmstrip.iosharness

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGBitmapContextCreate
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
import platform.CoreImage.CIImage
import platform.Foundation.NSData
import platform.Foundation.create

@OptIn(ExperimentalForeignApi::class)
public class HandoffImage internal constructor(
  private var image: CGImageRef?,
  private val ci: CIImage?,
) {
  public val widthPx: Int get() = image?.let { CGImageGetWidth(it).toInt() } ?: 0

  public val heightPx: Int get() = image?.let { CGImageGetHeight(it).toInt() } ?: 0

  public fun cgImage(): CGImageRef? = image

  public fun ciImage(): CIImage? = ci

  public fun toRgba8888(): ByteArray {
    val source = image ?: return ByteArray(0)
    val width = CGImageGetWidth(source).toInt()
    val height = CGImageGetHeight(source).toInt()
    val bytes = ByteArray(width * height * BYTES_PER_PIXEL)

    val colorSpace = CGColorSpaceCreateDeviceRGB()
    bytes.usePinned { pinned ->
      val context =
        CGBitmapContextCreate(
          data = pinned.addressOf(0),
          width = width.toULong(),
          height = height.toULong(),
          bitsPerComponent = 8uL,
          bytesPerRow = (width * BYTES_PER_PIXEL).toULong(),
          space = colorSpace,
          bitmapInfo = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
        )
      CGContextDrawImage(
        context,
        CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()),
        source,
      )
      CGContextRelease(context)
    }
    CGColorSpaceRelease(colorSpace)
    return bytes
  }

  public fun toNSData(): NSData {
    val bytes = toRgba8888()
    return bytes.usePinned { pinned ->
      NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
    }
  }

  public fun close() {
    image?.let(::CGImageRelease)
    image = null
  }

  private companion object {
    const val BYTES_PER_PIXEL = 4
  }
}

public sealed interface HandoffResult {
  public class Success(
    public val image: HandoffImage,
    public val presentationTimeMillis: Long,
  ) : HandoffResult

  public class Failure(
    public val message: String,
  ) : HandoffResult
}

@OptIn(ExperimentalForeignApi::class)
public object BridgeProbe {
  public fun byteArray(sizeBytes: Int): ByteArray = ByteArray(sizeBytes) { (it and 0x7F).toByte() }

  public fun nsData(sizeBytes: Int): NSData {
    val bytes = byteArray(sizeBytes)
    return bytes.usePinned { pinned ->
      NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
    }
  }
}

public class DurationExportProbe {
  public var duration: kotlin.time.Duration = kotlin.time.Duration.ZERO

  public fun takesDuration(value: kotlin.time.Duration): Long = value.inWholeMilliseconds

  public fun returnsDuration(): kotlin.time.Duration = duration

  public fun takesNullableDuration(value: kotlin.time.Duration?): Boolean = value != null

  public fun takesMillis(value: Long): Long = value
}

@OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)
public class HiddenProbe {
  public val visibleMillis: Long = 5_000L

  @kotlin.native.HiddenFromObjC
  public val hiddenDuration: kotlin.time.Duration
    get() = kotlin.time.Duration.ZERO

  @kotlin.native.HiddenFromObjC
  public fun hiddenTakesDuration(value: kotlin.time.Duration): Long = value.inWholeMilliseconds
}

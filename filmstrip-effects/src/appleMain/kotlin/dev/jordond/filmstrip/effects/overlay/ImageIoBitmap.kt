package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.animated.FrameSamples
import dev.jordond.filmstrip.picture.picturePeakBytes
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.usePinned
import platform.CoreFoundation.CFDataCreateWithBytesNoCopy
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFAllocatorMalloc
import platform.CoreGraphics.CGColorRenderingIntent
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceGetNumberOfComponents
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGDataProviderCopyData
import platform.CoreGraphics.CGDataProviderCreateWithCFData
import platform.CoreGraphics.CGDataProviderRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageCreate
import platform.CoreGraphics.CGImageGetBitmapInfo
import platform.CoreGraphics.CGImageGetBitsPerComponent
import platform.CoreGraphics.CGImageGetBitsPerPixel
import platform.CoreGraphics.CGImageGetBytesPerRow
import platform.CoreGraphics.CGImageGetColorSpace
import platform.CoreGraphics.CGImageGetDataProvider
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetRenderingIntent
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.kCGBitmapAlphaInfoMask
import platform.CoreGraphics.kCGBitmapByteOrder16Big
import platform.CoreGraphics.kCGBitmapByteOrder16Little
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.CoreGraphics.kCGBitmapByteOrder32Little
import platform.CoreGraphics.kCGBitmapByteOrderDefault
import platform.CoreGraphics.kCGBitmapByteOrderMask
import platform.CoreGraphics.kCGBitmapFloatComponents
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.ImageIO.CGImageSourceCreateImageAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.CGImageSourceGetPrimaryImageIndex
import platform.ImageIO.CGImageSourceRef
import platform.posix.free
import platform.posix.malloc
import platform.posix.memcpy

internal sealed interface PictureRead<out T> {
  class Read<out T>(
    val value: T,
  ) : PictureRead<T>

  data object Unreadable : PictureRead<Nothing>

  class Unsupported(
    val message: String,
  ) : PictureRead<Nothing>

  class Refused(
    val reason: String,
  ) : PictureRead<Nothing>
}

@OptIn(ExperimentalForeignApi::class)
internal fun CGImageSourceRef.bitmapCodes(): PictureRead<HeldCodes> {
  val decoded =
    CGImageSourceCreateImageAtIndex(this, CGImageSourceGetPrimaryImageIndex(this), null)
      ?: return PictureRead.Unreadable
  try {
    return decoded.bitmapCodes()
  } finally {
    CGImageRelease(decoded)
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun CGImageRef.bitmapCodes(ceiling: Long = PICTURE_PEAK_CEILING): PictureRead<HeldCodes> {
  val components = CGColorSpaceGetNumberOfComponents(CGImageGetColorSpace(this)).toInt()
  val copy =
    when (components) {
      RGB -> copied(ceiling)
      GREY -> greyAsRgba(ceiling)
      else -> return PictureRead.Refused("ImageIO decoded it to $components color components. $GREY_OR_RGB")
    }
  return copy.map { image -> image.heldCodes().also { CGImageRelease(image) } }
}

internal inline fun <T, R> PictureRead<T>.map(transform: (T) -> R): PictureRead<R> =
  when (this) {
    is PictureRead.Read -> PictureRead.Read(transform(value))
    is PictureRead.Refused -> this
    is PictureRead.Unsupported -> this
    PictureRead.Unreadable -> PictureRead.Unreadable
  }

@OptIn(ExperimentalForeignApi::class)
private fun CGImageRef.copied(ceiling: Long): PictureRead<CGImageRef> {
  val width = CGImageGetWidth(this).toLong()
  val height = CGImageGetHeight(this).toLong()
  val decode = bytesOf(CGImageGetBytesPerRow(this).toLong(), height)
  val peak = picturePeakBytes(held = decode, band = 0L, made = decode)
  if (peak == null || peak > ceiling) return PictureRead.Refused(tooLargeToCopy(width, height, ceiling))
  val samples = CGDataProviderCopyData(CGImageGetDataProvider(this)) ?: return PictureRead.Refused(SAMPLES_WITHHELD)
  try {
    return imageOf(samples, CGImageGetBitsPerPixel(this), CGImageGetBytesPerRow(this), CGImageGetBitmapInfo(this))
  } finally {
    CFRelease(samples)
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun CGImageRef.greyAsRgba(ceiling: Long): PictureRead<CGImageRef> {
  val info = CGImageGetBitmapInfo(this)
  val alpha = info and kCGBitmapAlphaInfoMask
  val depth = CGImageGetBitsPerComponent(this).toInt()
  val hasAlpha = alpha != CGImageAlphaInfo.kCGImageAlphaNone.value
  val sample = depth / BYTE_BITS
  val texel = if (hasAlpha) 2 * sample else sample
  val readable =
    (depth == EIGHT || depth == SIXTEEN) && info and kCGBitmapFloatComponents == 0u &&
      CGImageGetBitsPerPixel(this).toInt() == texel * BYTE_BITS && (!hasAlpha || alpha in ALPHA_LAST)
  if (!readable) {
    val samples = if (info and kCGBitmapFloatComponents == 0u) "integer" else "float"
    return PictureRead.Refused(
      "ImageIO decoded it to $depth-bit $samples grey with ${alphaName(alpha)} in ${byteOrderName(info)}. " +
        GREY_LAYOUTS,
    )
  }

  val width = CGImageGetWidth(this).toLong()
  val height = CGImageGetHeight(this).toLong()
  val row = CGImageGetBytesPerRow(this).toLong()
  val rgbaRow = width * RGBA * sample
  val size = bytesOf(rgbaRow, height)
  val decode = bytesOf(row, height)
  val peak = picturePeakBytes(held = decode, band = decode, made = size)
  val tooLarge = PictureRead.Refused(tooLargeToCopy(width, height, ceiling))
  if (size == null || peak == null || peak > ceiling) return tooLarge
  val samples = CGDataProviderCopyData(CGImageGetDataProvider(this)) ?: return PictureRead.Refused(SAMPLES_WITHHELD)
  val rgba: CPointer<ByteVar>
  try {
    val bytes = CFDataGetBytePtr(samples) ?: return PictureRead.Refused(SAMPLES_WITHHELD)
    if (CFDataGetLength(samples) < row * (height - 1) + width * texel) return PictureRead.Refused(SAMPLES_SHORT)
    rgba = malloc(size.convert())?.reinterpret() ?: return tooLarge
    for (y in 0 until height) {
      for (x in 0 until width) {
        val from = y * row + x * texel
        val to = y * rgbaRow + x * RGBA * sample
        repeat(sample) { byte ->
          val grey = bytes[from + byte].toByte()
          rgba[to + byte] = grey
          rgba[to + sample + byte] = grey
          rgba[to + 2 * sample + byte] = grey
          rgba[to + RGB * sample + byte] = if (hasAlpha) bytes[from + sample + byte].toByte() else OPAQUE_BYTE
        }
      }
    }
  } finally {
    CFRelease(samples)
  }
  val opaque = CGImageAlphaInfo.kCGImageAlphaNoneSkipLast.value
  val rgbaInfo = (info and kCGBitmapAlphaInfoMask.inv()) or if (hasAlpha) alpha else opaque
  val data = CFDataCreateWithBytesNoCopy(null, rgba.reinterpret(), size, kCFAllocatorMalloc)
  if (data == null) {
    free(rgba)
    return PictureRead.Refused(NO_COPY)
  }
  try {
    return imageOf(data, (RGBA * depth).toULong(), rgbaRow.toULong(), rgbaInfo, width.toInt(), height.toInt(), depth)
  } finally {
    CFRelease(data)
  }
}

internal fun tooLargeToCopy(
  width: Long,
  height: Long,
  ceiling: Long,
): String =
  "The $width by $height picture is too large to read. ImageIO's decode, the copy of its samples read out and the " +
    "image made of them must fit in $ceiling bytes."

private fun alphaName(alpha: UInt): String =
  CGImageAlphaInfo.entries.firstOrNull { it.value == alpha }?.name ?: "an unknown alpha layout"

private fun byteOrderName(info: UInt): String =
  when (info and kCGBitmapByteOrderMask) {
    kCGBitmapByteOrderDefault -> "kCGBitmapByteOrderDefault"
    kCGBitmapByteOrder16Little -> "kCGBitmapByteOrder16Little"
    kCGBitmapByteOrder32Little -> "kCGBitmapByteOrder32Little"
    kCGBitmapByteOrder16Big -> "kCGBitmapByteOrder16Big"
    kCGBitmapByteOrder32Big -> "kCGBitmapByteOrder32Big"
    else -> "an unknown byte order"
  }

@OptIn(ExperimentalForeignApi::class)
internal fun CGImageRef.imageOf(
  samples: CFDataRef,
  bitsPerPixel: ULong,
  bytesPerRow: ULong,
  bitmapInfo: UInt,
  width: Int = CGImageGetWidth(this).toInt(),
  height: Int = CGImageGetHeight(this).toInt(),
  depth: Int = CGImageGetBitsPerComponent(this).toInt(),
): PictureRead<CGImageRef> {
  val provider = CGDataProviderCreateWithCFData(samples) ?: return PictureRead.Refused(NO_COPY)
  val space = CGColorSpaceCreateDeviceRGB()
  val image =
    CGImageCreate(
      width = width.toULong(),
      height = height.toULong(),
      bitsPerComponent = depth.toULong(),
      bitsPerPixel = bitsPerPixel,
      bytesPerRow = bytesPerRow,
      space = space,
      bitmapInfo = bitmapInfo,
      provider = provider,
      decode = null,
      shouldInterpolate = false,
      intent = CGImageGetRenderingIntent(this),
    )
  CGColorSpaceRelease(space)
  CGDataProviderRelease(provider)
  return image?.let { PictureRead.Read(it) } ?: PictureRead.Refused(NO_COPY)
}

@OptIn(ExperimentalForeignApi::class)
internal fun FrameSamples.frameCodes(): PictureRead<HeldCodes> {
  val depth = if (sixteenBit) SIXTEEN else EIGHT
  val count = rgba.size
  val size = bytesOf(count.toLong() * (depth / BYTE_BITS), 1L) ?: return PictureRead.Refused(NO_COPY)
  val buffer: CPointer<ByteVar> = malloc(size.convert())?.reinterpret() ?: return PictureRead.Refused(NO_COPY)
  if (sixteenBit) {
    rgba.usePinned { memcpy(buffer, it.addressOf(0), size.convert()) }
  } else {
    for (index in 0 until count) {
      buffer[index] = (((rgba[index].toInt() and SAMPLE_MASK) + EIGHT_BIT_STEP / 2) / EIGHT_BIT_STEP).toByte()
    }
  }
  val data = CFDataCreateWithBytesNoCopy(null, buffer.reinterpret(), size, kCFAllocatorMalloc)
  if (data == null) {
    free(buffer)
    return PictureRead.Refused(NO_COPY)
  }
  val straightLast = CGImageAlphaInfo.kCGImageAlphaLast.value
  val info = if (sixteenBit) straightLast or kCGBitmapByteOrder16Little else straightLast
  try {
    val provider = CGDataProviderCreateWithCFData(data) ?: return PictureRead.Refused(NO_COPY)
    val space = CGColorSpaceCreateDeviceRGB()
    val image =
      CGImageCreate(
        width = width.toULong(),
        height = height.toULong(),
        bitsPerComponent = depth.toULong(),
        bitsPerPixel = (RGBA * depth).toULong(),
        bytesPerRow = (width.toLong() * RGBA * (depth / BYTE_BITS)).toULong(),
        space = space,
        bitmapInfo = info,
        provider = provider,
        decode = null,
        shouldInterpolate = false,
        intent = CGColorRenderingIntent.kCGRenderingIntentDefault,
      )
    CGColorSpaceRelease(space)
    CGDataProviderRelease(provider)
    if (image == null) return PictureRead.Refused(NO_COPY)
    return PictureRead.Read(image.heldCodes()).also { CGImageRelease(image) }
  } finally {
    CFRelease(data)
  }
}

internal const val SAMPLES_WITHHELD = "ImageIO decoded it and handed out none of its samples."

internal const val SAMPLES_SHORT: String = "ImageIO handed out fewer samples than the picture holds."
internal const val NO_COPY: String = "Core Graphics could not make an image of the samples ImageIO handed out."
private const val GREY_OR_RGB = "Only grey and RGB samples are read."
private const val GREY_LAYOUTS = "Grey is read at eight or sixteen bits, as integers, with no alpha or alpha last."

private val ALPHA_LAST =
  setOf(
    CGImageAlphaInfo.kCGImageAlphaLast.value,
    CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
  )

private const val RGB = 3
private const val RGBA = 4
private const val GREY = 1
private const val EIGHT = 8
private const val SIXTEEN = 16
private const val BYTE_BITS = 8
private const val OPAQUE_BYTE: Byte = -1

@OptIn(ExperimentalForeignApi::class)
internal inline fun <T> NSData.withImageSource(read: (CGImageSourceRef) -> T?): T? {
  val data: CFDataRef = CFBridgingRetain(this)?.reinterpret() ?: return null
  val source = CGImageSourceCreateWithData(data, null)
  CFRelease(data)
  if (source == null) return null
  try {
    return read(source)
  } finally {
    CFRelease(source)
  }
}

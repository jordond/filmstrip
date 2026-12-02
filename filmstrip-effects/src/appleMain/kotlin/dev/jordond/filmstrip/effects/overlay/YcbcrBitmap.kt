package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.YcbcrEvaluator
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.picturePeakBytes
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.plus
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreFoundation.CFDataCreateWithBytesNoCopy
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFAllocatorMalloc
import platform.CoreGraphics.CGDataProviderCopyData
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetBitmapInfo
import platform.CoreGraphics.CGImageGetBitsPerComponent
import platform.CoreGraphics.CGImageGetBitsPerPixel
import platform.CoreGraphics.CGImageGetBytesPerRow
import platform.CoreGraphics.CGImageGetDataProvider
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.kCGBitmapAlphaInfoMask
import platform.CoreGraphics.kCGBitmapByteOrder16Little
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.CoreGraphics.kCGBitmapByteOrder32Little
import platform.CoreGraphics.kCGBitmapByteOrderDefault
import platform.CoreGraphics.kCGBitmapByteOrderMask
import platform.CoreGraphics.kCGBitmapFloatComponents
import platform.Foundation.NSData
import platform.ImageIO.CGImageSourceCreateImageAtIndex
import platform.ImageIO.CGImageSourceGetPrimaryImageIndex
import platform.posix.free
import platform.posix.malloc
import platform.posix.memcpy
import kotlin.math.roundToInt

@OptIn(ExperimentalForeignApi::class)
internal fun NSData.evaluatedCodes(route: PictureRoute.Evaluated): PictureRead<HeldCodes> =
  withImageSource { source ->
    val decoded =
      CGImageSourceCreateImageAtIndex(source, CGImageSourceGetPrimaryImageIndex(source), null)
        ?: return@withImageSource PictureRead.Unreadable
    try {
      decoded.evaluatedCodes(route.evaluator, route.bitDepth)
    } finally {
      CGImageRelease(decoded)
    }
  } ?: PictureRead.Unreadable

@OptIn(ExperimentalForeignApi::class)
internal fun CGImageRef.evaluatedCodes(
  evaluator: YcbcrEvaluator,
  bitDepth: Int,
): PictureRead<HeldCodes> =
  evaluatedImage(evaluator, bitDepth).map { image -> image.heldCodes().also { CGImageRelease(image) } }

@OptIn(ExperimentalForeignApi::class)
internal fun CGImageRef.evaluatedImage(
  evaluator: YcbcrEvaluator,
  bitDepth: Int,
  ceiling: Long = PICTURE_PEAK_CEILING,
): PictureRead<CGImageRef> {
  val layout = codeLayout(bitDepth) ?: return PictureRead.Refused(unreadLayout(bitDepth))
  val width = CGImageGetWidth(this).toLong()
  val height = CGImageGetHeight(this).toLong()
  val row = CGImageGetBytesPerRow(this).toLong()
  val tooLargeRead = PictureRead.Refused(tooLarge(width, height, ceiling))
  val size = sixteenBitRgbaBytes(width, height) ?: return tooLargeRead
  val peak = evaluatedPeakBytes(size, row, height)
  if (peak == null || peak > ceiling) return tooLargeRead
  val samples = CGDataProviderCopyData(CGImageGetDataProvider(this)) ?: return PictureRead.Refused(SAMPLES_WITHHELD)
  val rgba: CPointer<UByteVar>
  try {
    val bytes = CFDataGetBytePtr(samples) ?: return PictureRead.Refused(SAMPLES_WITHHELD)
    if (CFDataGetLength(samples) < row * (height - 1) + width * TEXEL_BYTES) {
      return PictureRead.Refused(SAMPLES_SHORT)
    }
    rgba = malloc(size.convert())?.reinterpret() ?: return tooLargeRead
    try {
      evaluate(bytes, row, layout, evaluator, width.toInt(), height, rgba)
    } catch (thrown: Throwable) {
      free(rgba)
      throw thrown
    }
  } finally {
    CFRelease(samples)
  }
  val data = CFDataCreateWithBytesNoCopy(null, rgba, size, kCFAllocatorMalloc)
  if (data == null) {
    free(rgba)
    return PictureRead.Refused(NO_COPY)
  }
  val alpha = if (layout.alpha) CGImageAlphaInfo.kCGImageAlphaLast else CGImageAlphaInfo.kCGImageAlphaNoneSkipLast
  try {
    return imageOf(
      data,
      (RGBA * SIXTEEN).toULong(),
      (width * RGBA_BYTES).toULong(),
      kCGBitmapByteOrder16Little or alpha.value,
      width.toInt(),
      height.toInt(),
      SIXTEEN,
    )
  } finally {
    CFRelease(data)
  }
}

internal fun sixteenBitRgbaBytes(
  width: Long,
  height: Long,
): Long? {
  if (width < 0 || height < 0 || width > Int.MAX_VALUE / RGBA_BYTES) return null
  if (height != 0L && width > Long.MAX_VALUE / RGBA_BYTES / height) return null
  return width * height * RGBA_BYTES
}

internal fun evaluatedPeakBytes(
  result: Long,
  row: Long,
  height: Long,
): Long? {
  val decode = bytesOf(row, height)
  return picturePeakBytes(held = decode, band = decode, made = result)
}

internal fun tooLarge(
  width: Long,
  height: Long,
  ceiling: Long,
): String =
  "The $width by $height picture's sixteen-bit RGBA copy, eight bytes a texel, is too large to read. One row of it " +
    "must fit in an array, and the copy, ImageIO's decode and the samples read from it must fit in $ceiling bytes " +
    "and in the memory this process can allocate."

@OptIn(ExperimentalForeignApi::class)
private fun evaluate(
  bytes: CPointer<UByteVar>,
  row: Long,
  layout: CodeLayout,
  evaluator: YcbcrEvaluator,
  width: Int,
  height: Long,
  rgba: CPointer<UByteVar>,
) {
  val stored = ByteArray(width * TEXEL_BYTES)
  val written = ByteArray(width * RGBA * 2)
  val texel = IntArray(RGBA)
  val rgb = DoubleArray(3)
  stored.usePinned { from ->
    written.usePinned { to ->
      for (y in 0 until height) {
        memcpy(from.addressOf(0), bytes + y * row, stored.size.convert())
        for (x in 0 until width) {
          layout.read(stored, x * TEXEL_BYTES, texel)
          evaluator.rgb(texel[1], texel[2], texel[0], rgb)
          val at = x * RGBA * 2
          for (channel in 0 until RGBA) {
            val value = if (channel < 3) (rgb[channel] * TOP_SAMPLE).roundToInt() else texel[3]
            written[at + 2 * channel] = value.toByte()
            written[at + 2 * channel + 1] = (value shr BYTE_BITS).toByte()
          }
        }
        memcpy(rgba + y * written.size, to.addressOf(0), written.size.convert())
      }
    }
  }
}

private sealed class CodeLayout(
  val alpha: Boolean,
) {
  abstract fun read(
    bytes: ByteArray,
    at: Int,
    into: IntArray,
  )

  class EightBit(
    private val offsets: IntArray,
    alpha: Boolean,
  ) : CodeLayout(alpha) {
    override fun read(
      bytes: ByteArray,
      at: Int,
      into: IntArray,
    ) {
      for (channel in 0 until 3) into[channel] = bytes[at + offsets[channel]].toInt() and BYTE_MASK
      into[3] = if (alpha) (bytes[at + offsets[3]].toInt() and BYTE_MASK) * EIGHT_BIT_STEP else TOP_SAMPLE
    }
  }

  data object TenBit : CodeLayout(alpha = false) {
    override fun read(
      bytes: ByteArray,
      at: Int,
      into: IntArray,
    ) {
      var word = 0
      for (byte in 0 until TEXEL_BYTES) word = word or ((bytes[at + byte].toInt() and BYTE_MASK) shl (BYTE_BITS * byte))
      into[0] = (word shr (2 * TEN)) and TEN_BIT_MASK
      into[1] = (word shr TEN) and TEN_BIT_MASK
      into[2] = word and TEN_BIT_MASK
      into[3] = TOP_SAMPLE
    }
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun CGImageRef.codeLayout(bitDepth: Int): CodeLayout? {
  val info = CGImageGetBitmapInfo(this)
  val alpha = info and kCGBitmapAlphaInfoMask
  val order = info and kCGBitmapByteOrderMask
  val format = info and PIXEL_FORMAT_MASK
  val integer = info and kCGBitmapFloatComponents == 0u
  val depth = CGImageGetBitsPerComponent(this).toInt()
  if (!integer || depth != bitDepth || CGImageGetBitsPerPixel(this).toInt() != TEXEL_BYTES * BYTE_BITS) return null
  if (depth == TEN) {
    val skipFirst = CGImageAlphaInfo.kCGImageAlphaNoneSkipFirst.value
    val packed = format == RGB101010 && order == kCGBitmapByteOrder32Little && alpha == skipFirst
    return CodeLayout.TenBit.takeIf { packed }
  }
  if (depth != EIGHT || format != 0u) return null
  val first = alpha in ALPHA_FIRST
  if (!first && alpha !in ALPHA_LAST) return null
  val big = listOf(1, 2, 3, 0).takeIf { first } ?: listOf(0, 1, 2, 3)
  val offsets =
    when (order) {
      kCGBitmapByteOrderDefault, kCGBitmapByteOrder32Big -> big
      kCGBitmapByteOrder32Little -> big.map { TEXEL_BYTES - 1 - it }
      else -> return null
    }
  val stored = alpha == CGImageAlphaInfo.kCGImageAlphaFirst.value || alpha == CGImageAlphaInfo.kCGImageAlphaLast.value
  return CodeLayout.EightBit(offsets.toIntArray(), stored)
}

internal fun unreadLayout(bitDepth: Int): String =
  "ImageIO decoded the $bitDepth-bit picture to a layout its stored samples are not read from. Eight-bit samples " +
    "are read four bytes a texel without premultiplied alpha, and ten-bit ones packed into 32-bit little endian words."

private val ALPHA_LAST =
  setOf(CGImageAlphaInfo.kCGImageAlphaNoneSkipLast.value, CGImageAlphaInfo.kCGImageAlphaLast.value)
private val ALPHA_FIRST =
  setOf(CGImageAlphaInfo.kCGImageAlphaNoneSkipFirst.value, CGImageAlphaInfo.kCGImageAlphaFirst.value)

private const val PIXEL_FORMAT_MASK = 0xF0000u
private const val RGB101010 = 0x30000u

private const val RGBA = 4
private const val RGBA_BYTES = 8L
private const val TEXEL_BYTES = 4
private const val EIGHT = 8
private const val TEN = 10
private const val SIXTEEN = 16
private const val BYTE_BITS = 8
private const val BYTE_MASK = 0xFF
private const val TEN_BIT_MASK = 0x3FF

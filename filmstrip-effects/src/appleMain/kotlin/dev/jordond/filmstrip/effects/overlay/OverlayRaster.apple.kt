package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.style.FontWeight
import dev.jordond.filmstrip.style.TextAlignment
import dev.jordond.filmstrip.style.TextStyle
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cValue
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.useContents
import kotlinx.cinterop.value
import platform.CoreFoundation.CFAttributedStringCreate
import platform.CoreFoundation.CFDictionaryCreate
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRange
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGAffineTransformIdentity
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorCreate
import platform.CoreGraphics.CGColorRef
import platform.CoreGraphics.CGColorRelease
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextRef
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextSetFillColorWithColor
import platform.CoreGraphics.CGContextSetTextMatrix
import platform.CoreGraphics.CGFloatVar
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGPathCreateWithRect
import platform.CoreGraphics.CGPathRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreGraphics.kCGBitmapByteOrder16Little
import platform.CoreText.CTFontCreateCopyWithSymbolicTraits
import platform.CoreText.CTFontCreateUIFontForLanguage
import platform.CoreText.CTFontCreateWithName
import platform.CoreText.CTFontGetAscent
import platform.CoreText.CTFontGetCapHeight
import platform.CoreText.CTFontGetDescent
import platform.CoreText.CTFontRef
import platform.CoreText.CTFrameDraw
import platform.CoreText.CTFramesetterCreateFrame
import platform.CoreText.CTFramesetterCreateWithAttributedString
import platform.CoreText.CTFramesetterRef
import platform.CoreText.CTFramesetterSuggestFrameSizeWithConstraints
import platform.CoreText.CTParagraphStyleCreate
import platform.CoreText.CTParagraphStyleRef
import platform.CoreText.CTParagraphStyleSetting
import platform.CoreText.CTTextAlignment
import platform.CoreText.CTTextAlignmentVar
import platform.CoreText.kCTFontAttributeName
import platform.CoreText.kCTFontTraitBold
import platform.CoreText.kCTFontUIFontSystem
import platform.CoreText.kCTForegroundColorAttributeName
import platform.CoreText.kCTParagraphStyleAttributeName
import platform.CoreText.kCTParagraphStyleSpecifierAlignment
import platform.CoreText.kCTTextAlignmentCenter
import platform.CoreText.kCTTextAlignmentLeft
import platform.CoreText.kCTTextAlignmentRight
import kotlin.math.ceil

@OptIn(ExperimentalForeignApi::class)
internal fun rasterizeText(
  text: String,
  style: TextStyle,
  frame: Size,
  ceiling: Long = PICTURE_PEAK_CEILING,
  bitmapOf: (width: Int, height: Int) -> CGContextRef? = ::textBitmap,
): TextRaster<OverlayPixels> =
  laidOutText(text, style, frame) { framesetter, range, block, line ->
    if (line > CORE_TEXT_TALLEST_LINE) {
      TextRaster.Refused(textTooTallToLayOut(ceil(line).toLong()))
    } else if (block.width <= 0 || block.height <= 0) {
      TextRaster.Empty
    } else {
      draw(framesetter, range, block, style, style.platePaddingOn(frame), ceiling, bitmapOf)
    }
  } ?: TextRaster.Empty

@OptIn(ExperimentalForeignApi::class)
internal fun <T> laidOutText(
  text: String,
  style: TextStyle,
  frame: Size,
  use: (framesetter: CTFramesetterRef, range: CValue<CFRange>, block: Size, line: Double) -> T,
): T? {
  if (text.isEmpty() || frame.width <= 0 || frame.height <= 0) return null

  val font = fontFor(style, style.capHeightOn(frame)) ?: return null
  val string = CFStringCreateWithCString(null, text, kCFStringEncodingUTF8)
  if (string == null) {
    CFRelease(font)
    return null
  }

  val paragraph = paragraphStyle(style.alignment)
  val attributes = attributesOf(font, paragraph, style.color.argb)
  val attributed = attributes?.let { CFAttributedStringCreate(null, string, it) }
  val framesetter = attributed?.let { CTFramesetterCreateWithAttributedString(it) }

  val laidOut =
    framesetter?.let { setter ->
      val whole =
        cValue<CFRange> {
          location = 0
          length = 0
        }
      val wrapWidth = style.wrapWidthOn(frame).toDouble()
      val wrapped =
        CTFramesetterSuggestFrameSizeWithConstraints(
          framesetter = setter,
          stringRange = whole,
          frameAttributes = null,
          constraints = CGSizeMake(wrapWidth, UNBOUNDED),
          fitRange = null,
        ).useContents { width }

      val block =
        CTFramesetterSuggestFrameSizeWithConstraints(
          framesetter = setter,
          stringRange = whole,
          frameAttributes = null,
          constraints = CGSizeMake(ceil(wrapped).coerceAtLeast(1.0), UNBOUNDED),
          fitRange = null,
        ).useContents { Size(ceil(width).toInt(), ceil(height).toInt()) }

      use(setter, whole, block, CTFontGetAscent(font) + CTFontGetDescent(font))
    }

  framesetter?.let(::CFRelease)
  attributed?.let(::CFRelease)
  attributes?.let(::CFRelease)
  paragraph?.let(::CFRelease)
  CFRelease(string)
  CFRelease(font)
  return laidOut
}

@OptIn(ExperimentalForeignApi::class)
@Suppress("LongParameterList")
private fun draw(
  framesetter: CTFramesetterRef,
  range: CValue<CFRange>,
  block: Size,
  style: TextStyle,
  padding: Int,
  ceiling: Long,
  bitmapOf: (width: Int, height: Int) -> CGContextRef?,
): TextRaster.Made<OverlayPixels> {
  val wide = plateSide(block.width.toLong(), padding)
  val tall = plateSide(block.height.toLong(), padding)
  if (!textRasterFits(wide, tall, TEXT_TEXEL_BYTES, drawnBandBytes(wide, tall), ceiling)) {
    return TextRaster.Refused(textTooLargeToDraw(wide, tall, TEXT_TEXEL_BYTES, ceiling))
  }
  val width = wide.toInt()
  val height = tall.toInt()
  val unallocated = TextRaster.Refused(textAllocationFailed(width, height))

  val context = bitmapOf(width, height) ?: return unallocated

  style.backgroundColor?.let { plate ->
    context.fillWith(plate.argb)
    CGContextFillRect(context, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()))
  }
  CGContextSetTextMatrix(context, CGAffineTransformIdentity.readValue())

  val path =
    CGPathCreateWithRect(
      CGRectMake(padding.toDouble(), padding.toDouble(), block.width.toDouble(), block.height.toDouble()),
      null,
    )
  val frame = CTFramesetterCreateFrame(framesetter, range, path, null)
  if (frame != null) {
    CTFrameDraw(frame, context)
    CFRelease(frame)
  }
  path?.let(::CGPathRelease)

  val bitmap = CGBitmapContextCreateImage(context)
  CGContextRelease(context)
  if (bitmap == null) return unallocated

  val pixels = OverlayPixels(bitmap.heldCodes(), ceiling = ceiling)
  CGImageRelease(bitmap)
  return TextRaster.Drawn(pixels)
}

@OptIn(ExperimentalForeignApi::class)
internal fun textBitmap(
  width: Int,
  height: Int,
): CGContextRef? {
  val space = CGColorSpaceCreateDeviceRGB() ?: return null
  val context =
    CGBitmapContextCreate(
      data = null,
      width = width.toULong(),
      height = height.toULong(),
      bitsPerComponent = BITS_PER_COMPONENT,
      bytesPerRow = width.toULong() * TEXT_TEXEL_BYTES.toULong(),
      space = space,
      bitmapInfo = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder16Little,
    )
  CGColorSpaceRelease(space)
  return context
}

@OptIn(ExperimentalForeignApi::class)
private fun fontFor(
  style: TextStyle,
  target: Float,
): CTFontRef? {
  val probe = named(style.resolvedFontFamily, CAP_PROBE_SIZE.toDouble()) ?: return null
  val cap = CTFontGetCapHeight(probe)
  val size = if (cap > 0.0) CAP_PROBE_SIZE * target / cap else target.toDouble()
  CFRelease(probe)

  val plain = named(style.resolvedFontFamily, size) ?: return null
  if (style.weight != FontWeight.Bold) return plain

  val bold =
    CTFontCreateCopyWithSymbolicTraits(
      font = plain,
      size = size,
      matrix = null,
      symTraitValue = kCTFontTraitBold,
      symTraitMask = kCTFontTraitBold,
    )
  if (bold == null) return plain

  CFRelease(plain)
  return bold
}

@OptIn(ExperimentalForeignApi::class)
private fun named(
  family: String?,
  size: Double,
): CTFontRef? {
  if (family == null) return CTFontCreateUIFontForLanguage(kCTFontUIFontSystem, size, null)
  val name = CFStringCreateWithCString(null, family, kCFStringEncodingUTF8)
  val font = CTFontCreateWithName(name, size, null)
  name?.let(::CFRelease)
  return font ?: CTFontCreateUIFontForLanguage(kCTFontUIFontSystem, size, null)
}

@OptIn(ExperimentalForeignApi::class)
private fun paragraphStyle(alignment: TextAlignment): CTParagraphStyleRef? =
  memScoped {
    val value = alloc<CTTextAlignmentVar>()
    value.value = alignment.toCoreText()
    val setting =
      alloc<CTParagraphStyleSetting>().apply {
        spec = kCTParagraphStyleSpecifierAlignment
        valueSize = sizeOf<CTTextAlignmentVar>().toULong()
        this.value = value.ptr
      }
    CTParagraphStyleCreate(setting.ptr, 1u)
  }

@OptIn(ExperimentalForeignApi::class)
private fun attributesOf(
  font: CTFontRef,
  paragraph: CTParagraphStyleRef?,
  color: Int,
): CFDictionaryRef? {
  val ink = cgColorOf(color) ?: return null
  val attributes =
    memScoped {
      val count = if (paragraph == null) 2 else 3
      val keys = allocArray<COpaquePointerVar>(count)
      val values = allocArray<COpaquePointerVar>(count)
      keys[0] = kCTFontAttributeName
      values[0] = font
      keys[1] = kCTForegroundColorAttributeName
      values[1] = ink
      if (paragraph != null) {
        keys[2] = kCTParagraphStyleAttributeName
        values[2] = paragraph
      }

      CFDictionaryCreate(
        allocator = null,
        keys = keys,
        values = values,
        numValues = count.toLong(),
        keyCallBacks = kCFTypeDictionaryKeyCallBacks.ptr,
        valueCallBacks = kCFTypeDictionaryValueCallBacks.ptr,
      )
    }

  CGColorRelease(ink)
  return attributes
}

@OptIn(ExperimentalForeignApi::class)
private fun cgColorOf(argb: Int): CGColorRef? =
  memScoped {
    val space = CGColorSpaceCreateDeviceRGB() ?: return@memScoped null
    val components = allocArray<CGFloatVar>(RGBA)
    components[0] = ((argb shr 16) and BYTE) / FULL
    components[1] = ((argb shr 8) and BYTE) / FULL
    components[2] = (argb and BYTE) / FULL
    components[3] = ((argb shr 24) and BYTE) / FULL
    val color = CGColorCreate(space, components)
    CGColorSpaceRelease(space)
    color
  }

@OptIn(ExperimentalForeignApi::class)
private fun CPointer<*>.fillWith(argb: Int) {
  val color = cgColorOf(argb) ?: return
  CGContextSetFillColorWithColor(this.reinterpret(), color)
  CGColorRelease(color)
}

private fun TextAlignment.toCoreText(): CTTextAlignment =
  when (this) {
    TextAlignment.Start -> kCTTextAlignmentLeft
    TextAlignment.Center -> kCTTextAlignmentCenter
    TextAlignment.End -> kCTTextAlignmentRight
  }

private const val BITS_PER_COMPONENT = 16uL
private const val RGBA = 4
private const val BYTE = 0xFF
private const val FULL = 255.0

private const val UNBOUNDED = 1_000_000_000.0

internal const val CORE_TEXT_TALLEST_LINE: Double = 10_000_000.0

internal fun textTooTallToLayOut(line: Long): String =
  "The text is too large to draw. A line of it stands $line pixels tall, and Core Text lays out no line taller " +
    "than ${CORE_TEXT_TALLEST_LINE.toLong()} pixels."

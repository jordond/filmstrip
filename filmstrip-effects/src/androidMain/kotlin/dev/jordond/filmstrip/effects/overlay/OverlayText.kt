package dev.jordond.filmstrip.effects.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.SpannableString
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.createBitmap
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.style.FontWeight
import dev.jordond.filmstrip.style.TextAlignment
import dev.jordond.filmstrip.style.TextStyle
import java.nio.ByteBuffer
import kotlin.math.ceil

internal const val OPEN_GL_ES: String = "OpenGL ES"

internal fun rasterizeText(
  text: String,
  style: TextStyle,
  frame: Size,
  maxSide: Int,
  ceiling: Long = textCeiling(),
  bitmapOf: (width: Int, height: Int) -> Bitmap = ::textBitmap,
): TextRaster<TextSamples> {
  val padding = style.platePaddingOn(frame)
  val block =
    textBlock(text, style, frame)
      ?: return textSidesPastLayout(text, style, frame)?.let { (width, height) ->
        val (wide, tall) = plateSide(width, padding) to plateSide(height, padding)
        TextRaster.Refused(textTooLargeToDraw(wide, tall, TEXT_TEXEL_BYTES, ceiling))
      } ?: TextRaster.Empty
  val wide = plateSide(block.width.toLong(), padding)
  val tall = plateSide(block.height.toLong(), padding)
  if (!textRasterFits(wide, tall, TEXT_TEXEL_BYTES, textBandBytes(wide, tall), ceiling)) {
    return TextRaster.Refused(textTooLargeToDraw(wide, tall, TEXT_TEXEL_BYTES, ceiling))
  }
  val width = wide.toInt()
  val height = tall.toInt()
  if (!fitsTextureSide(width, height, maxSide)) {
    return TextRaster.Refused(textPastTextureSide(width, height, maxSide, OPEN_GL_ES))
  }

  return try {
    val glyphs =
      textCoverage(width, height, bitmapOf) { canvas ->
        canvas.translate(padding.toFloat(), padding.toFloat())
        block.draw(canvas)
      }
    TextRaster.Drawn(
      TextSamples(Size(width, height), platedSamples(glyphs, style.color.argb, style.backgroundColor?.argb)),
    )
  } catch (_: OutOfMemoryError) {
    TextRaster.Refused(textAllocationFailed(width, height))
  }
}

internal fun textBlock(
  text: String,
  style: TextStyle,
  frame: Size,
): StaticLayout? {
  val wrapped = wrappedText(text, style, frame) ?: return null
  if (wrapped.isPastLayout) return null
  val block = wrapped.paint.layout(text, wrapped.width.toInt().coerceAtLeast(1), wrapped.alignment)
  return block.takeIf { it.width > 0 && it.height > 0 }
}

internal fun textSidesPastLayout(
  text: String,
  style: TextStyle,
  frame: Size,
): Pair<Long, Long>? = wrappedText(text, style, frame)?.takeIf { it.isPastLayout }?.let { it.width to it.height }

private class WrappedText(
  val paint: TextPaint,
  val alignment: Layout.Alignment,
  val width: Long,
  val height: Long,
) {
  val isPastLayout: Boolean get() = width > Int.MAX_VALUE || height > Int.MAX_VALUE
}

private fun wrappedText(
  text: String,
  style: TextStyle,
  frame: Size,
): WrappedText? {
  if (text.isEmpty() || frame.width <= 0 || frame.height <= 0) return null
  val paint = textPaint(style, frame)
  val alignment = style.alignment.toLayout()
  val wrapped = paint.layout(text, style.wrapWidthOn(frame), alignment)
  val metrics = paint.fontMetrics
  val width = ceil(wrapped.widestLine().toDouble()).toLong()
  val lineHeight = ceil(metrics.descent.toDouble() - metrics.ascent).toLong()
  val lines = wrapped.lineCount.coerceAtLeast(1)
  val height = if (lineHeight > Long.MAX_VALUE / lines) Long.MAX_VALUE else lineHeight * lines
  return WrappedText(paint, alignment, width, height)
}

private fun textPaint(
  style: TextStyle,
  frame: Size,
): TextPaint =
  TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    typeface = typefaceFor(style.resolvedFontFamily, style.weight)
    color = style.color.argb or OPAQUE_ALPHA
    textSize = capHeightTextSize(style.capHeightOn(frame))
  }

private fun StaticLayout.widestLine(): Float = (0 until lineCount).maxOfOrNull { getLineWidth(it) } ?: 0f

internal fun textCoverage(
  width: Int,
  height: Int,
  bitmapOf: (width: Int, height: Int) -> Bitmap,
  draw: (Canvas) -> Unit,
): ByteArray {
  val bitmap = bitmapOf(width, height)
  try {
    check(bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.width == width && bitmap.height == height) {
      "Glyph coverage is drawn into a $width by $height ARGB_8888 bitmap, not ${bitmap.width} by ${bitmap.height} " +
        "${bitmap.config}."
    }
    draw(Canvas(bitmap))
    val glyphs = ByteArray(width * height * RGBA)
    bitmap.copyPixelsToBuffer(ByteBuffer.wrap(glyphs))
    glyphs.unpremultiply()
    return glyphs
  } finally {
    bitmap.recycle()
  }
}

private fun ByteArray.unpremultiply() {
  for (texel in indices step RGBA) {
    val alpha = this[texel + ALPHA].toInt() and BYTE_MASK
    if (alpha == 0 || alpha == TOP_CODE) continue
    for (channel in 0 until RGB) {
      val code = this[texel + channel].toInt() and BYTE_MASK
      this[texel + channel] = minOf(TOP_CODE, (code * TOP_CODE + alpha / 2) / alpha).toByte()
    }
  }
}

internal fun textBitmap(
  width: Int,
  height: Int,
): Bitmap = createBitmap(width, height)

internal fun textCeiling(heap: Long = Runtime.getRuntime().maxMemory()): Long =
  minOf(PICTURE_PEAK_CEILING, heap / HEAP_SHARE)

private fun TextPaint.capHeightTextSize(target: Float): Float {
  textSize = CAP_PROBE_SIZE
  val bounds = Rect()
  getTextBounds("H", 0, 1, bounds)
  val probed = bounds.height().toFloat()
  return if (probed > 0f) CAP_PROBE_SIZE * target / probed else target
}

private fun TextPaint.layout(
  text: String,
  width: Int,
  alignment: Layout.Alignment,
): StaticLayout =
  StaticLayout.Builder
    .obtain(SpannableString(text), 0, text.length, this, width)
    .setAlignment(alignment)
    .setIncludePad(false)
    .build()

private fun typefaceFor(
  family: String?,
  weight: FontWeight,
): Typeface {
  val base = family?.let { Typeface.create(it, Typeface.NORMAL) } ?: Typeface.DEFAULT
  return when (weight) {
    FontWeight.Regular -> {
      base
    }
    FontWeight.Bold -> {
      Typeface.create(base, Typeface.BOLD)
    }
    FontWeight.Medium -> {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Typeface.create(base, MEDIUM_WEIGHT, false)
      } else {
        base
      }
    }
  }
}

private fun TextAlignment.toLayout(): Layout.Alignment =
  when (this) {
    TextAlignment.Start -> Layout.Alignment.ALIGN_NORMAL
    TextAlignment.Center -> Layout.Alignment.ALIGN_CENTER
    TextAlignment.End -> Layout.Alignment.ALIGN_OPPOSITE
  }

private const val MEDIUM_WEIGHT = 500

private const val HEAP_SHARE = 2L

private const val OPAQUE_ALPHA = 0xFF000000.toInt()

private const val RGB = 3
private const val RGBA = 4
private const val ALPHA = 3
private const val BYTE_MASK = 0xFF

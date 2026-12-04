package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.style.FontWeight
import dev.jordond.filmstrip.style.TextAlignment
import dev.jordond.filmstrip.style.TextStyle
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.font.LineBreakMeasurer
import java.awt.font.TextAttribute
import java.awt.font.TextLayout
import java.awt.image.BufferedImage
import java.text.AttributedString
import kotlin.math.ceil

internal fun rasterizeText(
  text: String,
  style: TextStyle,
  frame: Size,
  ceiling: Long = PICTURE_PEAK_CEILING,
  fontOf: (family: String?, weight: FontWeight) -> Font? = ::awtFont,
): TextRaster<StoredPicture> {
  if (text.isEmpty() || frame.width <= 0 || frame.height <= 0) return TextRaster.Empty
  val probe = fontOf(style.resolvedFontFamily, style.weight) ?: return TextRaster.Refused(textNoFont(style))
  val missing = probe.firstMissingGlyph(text)
  if (missing != null) return TextRaster.Refused(textMissingGlyph(style, missing))
  val block = textBlock(text, style, frame, probe) ?: return TextRaster.Empty

  val padding = style.platePaddingOn(frame)
  val wide = plateSide(block.width, padding)
  val tall = plateSide(block.height, padding)
  if (!textRasterFits(wide, tall, TEXT_TEXEL_BYTES, jvmTextBandBytes(wide, tall), ceiling)) {
    return TextRaster.Refused(textTooLargeToDraw(wide, tall, TEXT_TEXEL_BYTES, ceiling))
  }
  val size = Size(wide.toInt(), tall.toInt())

  return try {
    val glyphs = textCoverage(size, style.color.argb) { draw -> block.drawOn(draw, padding.toFloat(), style.alignment) }
    val samples = platedSamples(glyphs, style.color.argb, style.backgroundColor?.argb)
    TextRaster.Drawn(StoredPicture(StoredSamples.Rgba16(samples), size, color = null))
  } catch (_: OutOfMemoryError) {
    TextRaster.Refused(textAllocationFailed(size.width, size.height))
  }
}

internal class TextBlock(
  val lines: List<TextLayout?>,
  val ascent: Float,
  val lineHeight: Float,
  val width: Long,
  val height: Long,
)

internal fun textBlock(
  text: String,
  style: TextStyle,
  frame: Size,
  probe: Font,
): TextBlock? {
  val probed = probe.capHeight()
  val cap = style.capHeightOn(frame)
  val font = probe.deriveFont(if (probed > 0f) probe.size2D * cap / probed else cap)
  val metrics = font.getLineMetrics(CAP_PROBE, RENDER_CONTEXT)
  val wrap = style.wrapWidthOn(frame).toFloat()

  val lines = text.split(LINE_BREAK).flatMap { paragraph -> font.wrapped(paragraph, wrap) }
  val widest = lines.maxOf { it?.visibleAdvance ?: 0f }
  val lineHeight = metrics.ascent + metrics.descent
  val width = ceil(widest.toDouble()).toLong().coerceAtLeast(1)
  val height = ceil(lineHeight.toDouble() * lines.size).toLong()
  return TextBlock(lines, metrics.ascent, lineHeight, width, height).takeIf { height > 0 }
}

internal fun jvmTextBandBytes(
  width: Long,
  height: Long,
): Long? {
  if (width <= 0 || height <= 0) return 0L
  return if (width > Long.MAX_VALUE / JVM_BAND_TEXEL_BYTES / height) null else width * height * JVM_BAND_TEXEL_BYTES
}

internal fun awtFont(
  family: String?,
  weight: FontWeight,
): Font? = awtFace(family, weight)?.takeIf { it.capHeight() > 0f }

private fun awtFace(
  family: String?,
  weight: FontWeight,
): Font? =
  try {
    val base = Font(family ?: Font.SANS_SERIF, if (weight == FontWeight.Bold) Font.BOLD else Font.PLAIN, 1)
    val face =
      if (weight == FontWeight.Medium) {
        base.deriveFont(mapOf(TextAttribute.WEIGHT to TextAttribute.WEIGHT_MEDIUM))
      } else {
        base
      }
    face.deriveFont(CAP_PROBE_SIZE).takeIf { it.canDisplayUpTo(CAP_PROBE) == -1 }
  } catch (_: IllegalArgumentException) {
    null
  } catch (awtFontConfigFailure: Error) {
    null
  }

internal fun textNoFont(style: TextStyle): String =
  "No font could draw the text in ${familyOf(style)}. This backend draws text with the fonts the JVM finds on this " +
    "machine, and it found none that draws it. Install a font, such as fonts-dejavu-core on Debian or Ubuntu."

internal fun textMissingGlyph(
  style: TextStyle,
  codePoint: Int,
): String =
  "The font for ${familyOf(style)} has no glyph for ${"U+%04X".format(codePoint)}, so it would draw as an empty box. " +
    "This backend draws text with the fonts the JVM finds on this machine. " +
    "Install a font that covers the character, or name a family that does."

private fun familyOf(style: TextStyle): String = style.resolvedFontFamily ?: "the platform's default sans serif"

private fun Font.firstMissingGlyph(text: String): Int? =
  text.codePoints().toArray().firstOrNull { codePoint ->
    !Character.isWhitespace(codePoint) && !Character.isISOControl(codePoint) && !canDisplay(codePoint)
  }

private fun Font.capHeight(): Float = createGlyphVector(RENDER_CONTEXT, CAP_PROBE).visualBounds.height.toFloat()

private fun Font.wrapped(
  paragraph: String,
  wrap: Float,
): List<TextLayout?> {
  if (paragraph.isEmpty()) return listOf(null)
  val styled = AttributedString(paragraph).apply { addAttribute(TextAttribute.FONT, this@wrapped) }
  val measurer = LineBreakMeasurer(styled.iterator, RENDER_CONTEXT)
  return buildList {
    while (measurer.position < paragraph.length) add(measurer.nextLayout(wrap))
  }
}

private fun TextBlock.drawOn(
  draw: Graphics2D,
  padding: Float,
  alignment: TextAlignment,
) {
  lines.forEachIndexed { index, line ->
    if (line == null) return@forEachIndexed
    val slack = width - line.visibleAdvance
    val x =
      when (alignment) {
        TextAlignment.Start -> 0f
        TextAlignment.Center -> slack / 2f
        TextAlignment.End -> slack
      }
    line.draw(draw, padding + x, padding + ascent + index * lineHeight)
  }
}

private fun textCoverage(
  size: Size,
  color: Int,
  draw: (Graphics2D) -> Unit,
): ByteArray {
  val image = BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB)
  val graphics = image.createGraphics()
  try {
    graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
    graphics.color = Color(color and RGB_MASK)
    draw(graphics)
  } finally {
    graphics.dispose()
  }
  val argb = image.getRGB(0, 0, size.width, size.height, null, 0, size.width)
  val glyphs = ByteArray(argb.size * RGBA)
  argb.forEachIndexed { texel, value ->
    val offset = texel * RGBA
    glyphs[offset] = (value shr RED_SHIFT).toByte()
    glyphs[offset + 1] = (value shr GREEN_SHIFT).toByte()
    glyphs[offset + 2] = value.toByte()
    glyphs[offset + ALPHA] = (value ushr ALPHA_SHIFT).toByte()
  }
  return glyphs
}

private val RENDER_CONTEXT = FontRenderContext(null, true, true)

private const val CAP_PROBE = "H"
private const val LINE_BREAK = '\n'

private const val JVM_BAND_TEXEL_BYTES = 8L

private const val RGB_MASK = 0xFFFFFF
private const val RGBA = 4
private const val ALPHA = 3
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val ALPHA_SHIFT = 24

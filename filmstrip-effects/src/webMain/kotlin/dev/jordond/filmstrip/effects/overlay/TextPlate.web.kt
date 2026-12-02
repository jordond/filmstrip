@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.media.toByteArray
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsException
import kotlin.js.thrownValue

internal const val TEXT_TILE_SIDE: Int = 2048

internal class TextTile(
  val left: Int,
  val top: Int,
  val right: Int,
  val bottom: Int,
)

internal fun textCoverage(
  width: Long,
  height: Long,
  ink: Int,
  maxSide: Int,
  ceiling: Long = PICTURE_PEAK_CEILING,
  tileSide: Int = TEXT_TILE_SIDE,
  tileCanvas: (Int, Int) -> OffscreenCanvas = { tileWidth, tileHeight -> OffscreenCanvas(tileWidth, tileHeight) },
  draw: (OverlayContext2D, TextTile) -> Unit,
): TextRaster.Made<ByteArray> {
  if (!textRasterFits(width, height, TEXT_TEXEL_BYTES, uploadCopyBytes(width, height), ceiling)) {
    return TextRaster.Refused(textTooLargeToDraw(width, height, TEXT_TEXEL_BYTES, ceiling))
  }
  val wide = width.toInt()
  val tall = height.toInt()
  if (!fitsTextureSide(wide, tall, maxSide)) {
    return TextRaster.Refused(textPastTextureSide(wide, tall, maxSide, WEBGL))
  }

  val bytes = width * height * RGBA_CHANNELS
  val coverage =
    (if (bytes <= Int.MAX_VALUE) allocatedOrNull { ByteArray(bytes.toInt()) } else null)
      ?: return unallocated(wide, tall)
  for (top in 0 until tall step tileSide) {
    for (left in 0 until wide step tileSide) {
      val tileWidth = minOf(tileSide, wide - left)
      val tileHeight = minOf(tileSide, tall - top)
      val tile = tileCanvas(tileWidth, tileHeight)
      val read =
        try {
          val context = tile.getContext(CONTEXT_2D) ?: return unallocated(wide, tall)
          context.fillStyle = opaqueCssOf(ink)
          context.translate(-left.toDouble(), -top.toDouble())
          draw(context, TextTile(left, top, left + tileWidth, top + tileHeight))
          allocatedOrNull {
            context
              .getImageData(0, 0, tileWidth, tileHeight)
              .data.buffer
              .toByteArray()
          } ?: return unallocated(wide, tall)
        } finally {
          tile.width = 0
          tile.height = 0
        }

      val rowBytes = tileWidth * RGBA_CHANNELS
      for (row in 0 until tileHeight) {
        val at = ((top + row) * wide + left) * RGBA_CHANNELS
        read.copyInto(coverage, at, row * rowBytes, (row + 1) * rowBytes)
      }
    }
  }
  return TextRaster.Drawn(coverage)
}

internal fun <T : Any> allocatedOrNull(make: () -> T): T? =
  try {
    make()
  } catch (thrown: JsException) {
    if (thrown.thrownValue is RangeError) null else throw thrown
  }

private external class RangeError : JsAny

private fun unallocated(
  width: Int,
  height: Int,
): TextRaster.Refused = TextRaster.Refused(textAllocationFailed(width, height))

private fun uploadCopyBytes(
  width: Long,
  height: Long,
): Long? {
  if (width !in 0..Int.MAX_VALUE || height !in 0..Int.MAX_VALUE) return null
  val texels = width * height
  return if (texels > Long.MAX_VALUE / FLOAT_TEXEL_BYTES) null else texels * FLOAT_TEXEL_BYTES
}

private fun opaqueCssOf(argb: Int): String =
  RGB_SHIFTS.joinToString(prefix = "rgb(", postfix = ")") { "${(argb ushr it) and BYTE_MASK}" }

private const val RGBA_CHANNELS = 4
private val RGB_SHIFTS = intArrayOf(16, 8, 0)
private const val BYTE_MASK = 0xFF

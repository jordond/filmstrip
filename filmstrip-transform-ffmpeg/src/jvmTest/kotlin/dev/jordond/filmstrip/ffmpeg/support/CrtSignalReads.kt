package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.effects.filters.crt.Crt
import dev.jordond.filmstrip.effects.filters.crt.CrtParams
import dev.jordond.filmstrip.effects.filters.crt.CrtSignal
import kotlin.math.abs
import kotlin.math.max

internal const val CRT_LUMA_CODES = 3.0
internal const val CRT_CHROMA_CODES = 3.0

internal class CrtMiss(
  val luma: Double,
  val chroma: Double,
  val change: Double,
)

internal fun crtMissOf(
  frame: Yuv420Frame,
  plain: ByteArray,
  crt: Crt,
): CrtMiss {
  val width = frame.width
  val height = frame.height
  val params = CrtParams.of(crt)
  val wanted = { x: Int, y: Int ->
    CrtSignal.pixelAt((x + 0.5) / width, (y + 0.5) / height, width, height, params) { column, row ->
      DoubleArray(RGB_CHANNELS) { plain.channelAt(width, column, row, it) / FULL }
    }
  }
  val rows =
    readsAcross(height) { row -> crtLit(width / 2, row, width, height, params.barrelK) }
  val columns =
    readsAcross(width) { column -> crtLit(column, height / 2, width, height, params.barrelK) }
  var luma = 0.0
  var chroma = 0.0
  rows.forEach { y ->
    columns.forEach { x ->
      luma = max(luma, abs(frame.luma(x, y) - lumaCode(wanted(x, y))))
      val sampleX = x / 2
      val sampleY = y / 2
      if (sampleX * 2 + 1 < width && sampleY * 2 + 1 < height) {
        val covered =
          listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1).map { (dx, dy) -> wanted(sampleX * 2 + dx, sampleY * 2 + dy) }
        chroma = max(chroma, abs(frame.cb(sampleX, sampleY) - covered.map(::cbCode).average()))
        chroma = max(chroma, abs(frame.cr(sampleX, sampleY) - covered.map(::crCode).average()))
      }
    }
  }
  var change = 0.0
  (-MIDDLE_READS..MIDDLE_READS).forEach { offset ->
    val x = width / 2 + offset
    val y = height / 2 + offset
    val untouched = lumaCode(DoubleArray(RGB_CHANNELS) { plain.channelAt(width, x, y, it) / FULL })
    change = max(change, abs(frame.luma(x, y) - untouched))
  }
  return CrtMiss(luma, chroma, change)
}

internal fun crtLit(
  column: Int,
  row: Int,
  width: Int,
  height: Int,
  k: Double,
): Boolean = CrtSignal.coverageAt((column + 0.5) / width, (row + 0.5) / height, width, height, k) > 0.0

private fun readsAcross(
  size: Int,
  lit: (Int) -> Boolean,
): List<Int> {
  val edge = (0 until size).first(lit)
  val spread = (0 until SPREAD_READS).map { it * (size - 1) / (SPREAD_READS - 1) }
  val atEdge = listOf(edge - 1, edge, edge + 1, size - edge - 2, size - edge - 1, size - edge)
  val middle = (-MIDDLE_READS..MIDDLE_READS).map { size / 2 + it }
  return (spread + atEdge + middle).filter { it in 0 until size }.distinct()
}

private fun lumaOf(rgb: DoubleArray): Double =
  BT709_KR * rgb[0] + (1.0 - BT709_KR - BT709_KB) * rgb[1] + BT709_KB * rgb[2]

internal fun lumaCode(rgb: DoubleArray): Double = LUMA_BLACK + LUMA_CODES * lumaOf(rgb)

internal fun cbCode(rgb: DoubleArray): Double =
  MID_CHROMA + CHROMA_CODES * (rgb[2] - lumaOf(rgb)) / (2.0 * (1.0 - BT709_KB))

internal fun crCode(rgb: DoubleArray): Double =
  MID_CHROMA + CHROMA_CODES * (rgb[0] - lumaOf(rgb)) / (2.0 * (1.0 - BT709_KR))

private const val BT709_KR = 0.2126
private const val BT709_KB = 0.0722
private const val RGB_CHANNELS = 3
private const val SPREAD_READS = 9
private const val MIDDLE_READS = 6
private const val LUMA_BLACK = 16.0
private const val LUMA_CODES = 219.0
private const val MID_CHROMA = 128.0
private const val CHROMA_CODES = 224.0

package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.test.HeifStills.int32
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

public object SpriteSheets {
  public const val COLUMNS: Int = 4

  public const val ROWS: Int = 3

  public val CELL: Size = Size(32, 16)

  public val SHEET: Size = Size(CELL.width * COLUMNS, CELL.height * ROWS)

  public const val RING: Int = 0xFFFF00FF.toInt()

  public val UNDIVISIBLE: Size = Size(SHEET.width + 2, SHEET.height)

  private val UNEVEN_PATTERN: List<Duration> =
    listOf(100.milliseconds, 30.milliseconds, 250.milliseconds, 40.milliseconds, 70.milliseconds)

  public val UNEVEN: List<Duration> = List(COLUMNS * ROWS) { UNEVEN_PATTERN[it % UNEVEN_PATTERN.size] }

  private val COLORS: List<Int> =
    listOf(
      0xFFE02020,
      0xFF20C020,
      0xFF2040E0,
      0xFFE0E020,
      0xFF20E0E0,
      0xFFE08020,
      0xFF8020E0,
      0xFF808080,
      0xFFA04040,
      0xFF40A040,
      0xFF4040A0,
      0xFFA0A040,
    ).map { it.toInt() }

  private const val BITS = 8
  private const val SQUARE_STEP = 3
  private const val SQUARE_LEFT = 2
  private const val SQUARE_ROW = 7
  private const val BYTE = 0xFF
  private const val RED_SHIFT = 16
  private const val GREEN_SHIFT = 8
  private const val FLAT_TOLERANCE = 3
  private const val EIGHT_BITS: Byte = 8
  private const val SIXTEEN_BITS: Byte = 16
  private const val RGBA: Byte = 6

  public fun colorOf(index: Int): Int = COLORS[index]

  public fun cellPixels(index: Int): IntArray {
    val texels = IntArray(CELL.width * CELL.height) { colorOf(index) }
    for (row in 0 until CELL.height) {
      for (column in 0 until CELL.width) {
        if (row == 0 || column == 0 || row == CELL.height - 1 || column == CELL.width - 1) {
          texels[row * CELL.width + column] = RING
        }
      }
    }
    for (bit in 0 until BITS) {
      val set = (index shr (BITS - 1 - bit)) and 1 == 1
      for (row in SQUARE_ROW..SQUARE_ROW + 1) {
        for (column in squareLeft(bit)..squareLeft(bit) + 1) {
          texels[row * CELL.width + column] = if (set) WHITE else BLACK
        }
      }
    }
    return texels
  }

  public fun pixels(frames: Int = COLUMNS * ROWS): IntArray {
    require(frames in 1..COLUMNS * ROWS) { "A sheet holds 1 to ${COLUMNS * ROWS} frames, not $frames." }
    val texels = IntArray(SHEET.width * SHEET.height)
    for (index in 0 until frames) {
      val cell = cellPixels(index)
      val left = (index % COLUMNS) * CELL.width
      val top = (index / COLUMNS) * CELL.height
      for (row in 0 until CELL.height) {
        cell.copyInto(texels, (top + row) * SHEET.width + left, row * CELL.width, (row + 1) * CELL.width)
      }
    }
    return texels
  }

  public fun indexOf(cell: IntArray): Int {
    requireCell(cell)
    return CounterCells.indexOf(cell)
  }

  public fun bledTexels(cell: IntArray): Int {
    requireCell(cell)
    var bled = 0
    for (row in 0 until CELL.height) {
      for (column in 0 until CELL.width) {
        val onRing = row == 0 || column == 0 || row == CELL.height - 1 || column == CELL.width - 1
        if (onRing && cell[row * CELL.width + column] != RING) bled++
      }
    }
    return bled
  }

  public fun png(frames: Int = COLUMNS * ROWS): ByteArray = rgbaPng(SHEET, pixels(frames), EIGHT_BITS)

  public fun sixteenBitPng(): ByteArray = rgbaPng(SHEET, pixels(), SIXTEEN_BITS)

  public fun orientedPng(): ByteArray {
    val shown = pixels()
    val stored = Size(SHEET.height, SHEET.width)
    val texels = IntArray(stored.width * stored.height)
    for (y in 0 until stored.height) {
      for (x in 0 until stored.width) {
        texels[y * stored.width + x] = shown[x * SHEET.width + (stored.height - 1 - y)]
      }
    }
    return OrientedPictures.taggedPng(rgbaPng(stored, texels, EIGHT_BITS), ORIENTATION_CLOCKWISE)
  }

  public fun flatPixels(): IntArray {
    val texels = IntArray(SHEET.width * SHEET.height)
    for (y in 0 until SHEET.height) {
      for (x in 0 until SHEET.width) {
        texels[y * SHEET.width + x] = colorOf(y / CELL.height * COLUMNS + x / CELL.width)
      }
    }
    return texels
  }

  public fun flatPng(): ByteArray = rgbaPng(SHEET, flatPixels(), EIGHT_BITS)

  public fun foreignTexels(
    frame: IntArray,
    index: Int,
    tolerance: Int = FLAT_TOLERANCE,
  ): Int {
    val own = colorOf(index)
    val channels = intArrayOf(own shr RED_SHIFT and BYTE, own shr GREEN_SHIFT and BYTE, own and BYTE)
    val widest = channels.indices.maxBy { channels[it] }
    var foreign = 0
    for (texel in frame) {
      val read = intArrayOf(texel shr RED_SHIFT and BYTE, texel shr GREEN_SHIFT and BYTE, texel and BYTE)
      if (read.all { it == 0 }) continue
      val coverage = read[widest].toFloat() / channels[widest]
      if (channels.indices.any { abs(channels[it] * coverage - read[it]) > tolerance }) foreign++
    }
    return foreign
  }

  public fun undivisiblePng(): ByteArray = OverlayPixels.pngOf(UNDIVISIBLE, COLORS[0])

  private const val ORIENTATION_CLOCKWISE = 6
  private const val WHITE = 0xFFFFFFFF.toInt()
  private const val BLACK = 0xFF000000.toInt()

  private fun requireCell(cell: IntArray) {
    val texels = CELL.width * CELL.height
    require(cell.size == texels) { "A cell holds $texels texels, not ${cell.size}." }
  }

  private fun squareLeft(bit: Int): Int = SQUARE_LEFT + SQUARE_STEP * bit

  private fun rgbaPng(
    size: Size,
    texels: IntArray,
    bitDepth: Byte,
  ): ByteArray {
    val wide = bitDepth == SIXTEEN_BITS
    val rows = ArrayList<Byte>()
    for (row in 0 until size.height) {
      rows += 0
      for (column in 0 until size.width) {
        val texel = texels[row * size.width + column]
        for (shift in intArrayOf(16, 8, 0, 24)) {
          val sample = (texel shr shift) and 0xFF
          if (wide) rows += sample.toByte()
          rows += sample.toByte()
        }
      }
    }
    val header = int32(size.width) + int32(size.height) + byteArrayOf(bitDepth, RGBA, 0, 0, 0)
    return byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
      OverlayPixels.chunk("IHDR", header) +
      OverlayPixels.chunk("IDAT", OverlayPixels.zlibStored(rows.toByteArray())) +
      OverlayPixels.chunk("IEND", ByteArray(0))
  }
}

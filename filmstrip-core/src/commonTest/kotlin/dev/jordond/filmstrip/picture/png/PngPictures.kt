package dev.jordond.filmstrip.picture.png

import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.fixtures.adler32Of
import dev.jordond.filmstrip.picture.fixtures.bytes
import dev.jordond.filmstrip.picture.fixtures.crc32Of
import dev.jordond.filmstrip.picture.fixtures.png
import dev.jordond.filmstrip.picture.fixtures.pngChunk
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlin.math.abs
import kotlin.random.Random

internal val PNG_SAMPLES_PER_PIXEL = mapOf(0 to 1, 2 to 3, 3 to 1, 4 to 2, 6 to 4)

internal val PNG_FORMATS =
  listOf(0 to 1, 0 to 2, 0 to 4, 0 to 8, 0 to 16, 2 to 8, 2 to 16, 3 to 1, 3 to 2, 3 to 4, 3 to 8, 4 to 8, 4 to 16) +
    listOf(6 to 8, 6 to 16)

internal val FILTER_STRATEGIES: List<(Int) -> Int> =
  List(5) { type -> { _: Int -> type } } + listOf({ row: Int -> row % 5 }, { row: Int -> Random(row).nextInt(5) })

internal fun pixels(png: ByteArray): List<List<Int>> {
  val decoded = pngSamples(png).shouldNotBeNull()
  return decoded.rgba.map { it.toInt() and 0xFFFF }.chunked(4)
}

internal fun randomSamples(
  random: Random,
  width: Int,
  height: Int,
  colorType: Int,
  depth: Int,
): IntArray {
  val bound = if (colorType == 3) minOf(1 shl depth, 256) else 1 shl depth
  return IntArray(width * height * PNG_SAMPLES_PER_PIXEL.getValue(colorType)) { random.nextInt(bound) }
}

internal fun encodePng(
  width: Int,
  height: Int,
  colorType: Int,
  depth: Int,
  samples: IntArray,
  interlaced: Boolean = false,
  filter: (row: Int) -> Int = { 0 },
  palette: ByteArray? = null,
  transparency: ByteArray? = null,
  imageDataChunk: Int = Int.MAX_VALUE,
  zlib: (ByteArray) -> ByteArray = ::storedZlibBlocks,
): ByteArray {
  val imageData = pngImageData(width, height, colorType, depth, samples, interlaced, filter)
  return pngFile(width, height, colorType, depth, zlib(imageData), interlaced, palette, transparency, imageDataChunk)
}

internal fun pngFile(
  width: Int,
  height: Int,
  colorType: Int,
  depth: Int,
  compressed: ByteArray,
  interlaced: Boolean = false,
  palette: ByteArray? = null,
  transparency: ByteArray? = null,
  imageDataChunk: Int = Int.MAX_VALUE,
  extraChunks: List<ByteArray> = emptyList(),
): ByteArray =
  bytes {
    raw(PNG_SIGNATURE)
    pngChunk("IHDR", pngHeader(width, height, depth, colorType, if (interlaced) 1 else 0))
    extraChunks.forEach { raw(it) }
    palette?.let { pngChunk("PLTE", it) }
    transparency?.let { pngChunk("tRNS", it) }
    for (start in compressed.indices step imageDataChunk) {
      pngChunk("IDAT", compressed.copyOfRange(start, minOf(compressed.size, start + imageDataChunk)))
    }
    if (compressed.isEmpty()) pngChunk("IDAT", compressed)
    pngChunk("IEND", ByteArray(0))
  }

internal fun pngHeader(
  width: Int,
  height: Int,
  depth: Int,
  colorType: Int,
  interlace: Int,
): ByteArray =
  bytes {
    u32(width.toLong())
    u32(height.toLong())
    u8(depth)
    u8(colorType)
    u8(0)
    u8(0)
    u8(interlace)
  }

internal fun pngImageData(
  width: Int,
  height: Int,
  colorType: Int,
  depth: Int,
  samples: IntArray,
  interlaced: Boolean,
  filter: (row: Int) -> Int,
): ByteArray {
  val channels = PNG_SAMPLES_PER_PIXEL.getValue(colorType)
  val stride = maxOf(1, channels * depth / 8)
  val passes = if (interlaced) TEST_ADAM7 else listOf(intArrayOf(0, 0, 1, 1))
  var storedRow = 0
  return bytes {
    for ((x0, y0, xStep, yStep) in passes) {
      val columns = (x0 until width step xStep).toList()
      val rows = (y0 until height step yStep).toList()
      if (columns.isEmpty() || rows.isEmpty()) continue
      var above: ByteArray? = null
      for (y in rows) {
        val values = columns.flatMap { x -> (0 until channels).map { samples[(y * width + x) * channels + it] } }
        val line = packRow(values, depth)
        val type = filter(storedRow++)
        u8(type)
        raw(filterRow(type, line, above, stride))
        above = line
      }
    }
  }
}

internal fun storedZlibBlocks(data: ByteArray): ByteArray =
  bytes {
    u8(0x78)
    u8(0x01)
    val starts = if (data.isEmpty()) listOf(0) else data.indices.step(MAX_STORED_BLOCK).toList()
    for ((index, start) in starts.withIndex()) {
      val block = data.copyOfRange(start, minOf(data.size, start + MAX_STORED_BLOCK))
      u8(if (index == starts.lastIndex) 1 else 0)
      u16(block.size, little = true)
      u16(block.size.inv() and 0xFFFF, little = true)
      raw(block)
    }
    u32(adler32Of(data))
  }

internal fun withFixedCrcs(png: ByteArray): ByteArray {
  val fixed = png.copyOf()
  var pos = 8
  while (pos + 8 <= fixed.size) {
    val length = ByteView(fixed, fixed.size).u32(pos)
    val end = pos + 8 + length
    if (length > Int.MAX_VALUE || end + 4 > fixed.size) break
    val crc = crc32Of(fixed.copyOfRange(pos + 4, end.toInt()))
    for (index in 0 until 4) fixed[end.toInt() + index] = (crc ushr (24 - index * 8)).toByte()
    pos = end.toInt() + 4
  }
  return fixed
}

private fun packRow(
  values: List<Int>,
  depth: Int,
): ByteArray =
  when (depth) {
    16 -> ByteArray(values.size * 2) { (values[it / 2] ushr if (it % 2 == 0) 8 else 0).toByte() }
    8 -> ByteArray(values.size) { values[it].toByte() }
    else -> packBits(values, depth)
  }

private fun packBits(
  values: List<Int>,
  depth: Int,
): ByteArray {
  val row = ByteArray((values.size * depth + 7) / 8)
  for ((index, value) in values.withIndex()) {
    val bit = index * depth
    row[bit / 8] = (row[bit / 8].toInt() or (value shl (8 - depth - bit % 8))).toByte()
  }
  return row
}

private fun filterRow(
  type: Int,
  line: ByteArray,
  above: ByteArray?,
  stride: Int,
): ByteArray =
  ByteArray(line.size) { i ->
    val a = if (i >= stride) line[i - stride].toInt() and 0xFF else 0
    val b = above?.let { it[i].toInt() and 0xFF } ?: 0
    val c = if (above != null && i >= stride) above[i - stride].toInt() and 0xFF else 0
    val predicted =
      when (type) {
        0 -> 0
        1 -> a
        2 -> b
        3 -> (a + b) / 2
        else -> paethPredictor(a, b, c)
      }
    (line[i] - predicted).toByte()
  }

private fun paethPredictor(
  a: Int,
  b: Int,
  c: Int,
): Int {
  val p = a + b - c
  val pa = abs(p - a)
  val pb = abs(p - b)
  val pc = abs(p - c)
  return when {
    pa <= pb && pa <= pc -> a
    pb <= pc -> b
    else -> c
  }
}

private const val MAX_STORED_BLOCK = 65535

private val TEST_ADAM7 =
  listOf(
    intArrayOf(0, 0, 8, 8),
    intArrayOf(4, 0, 8, 8),
    intArrayOf(0, 4, 4, 8),
    intArrayOf(2, 0, 4, 4),
    intArrayOf(0, 2, 2, 4),
    intArrayOf(1, 0, 2, 2),
    intArrayOf(0, 1, 1, 2),
  )

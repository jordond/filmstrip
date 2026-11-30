package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.pictureColorFromDecodedPng
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test

/**
 * [decodedPng] reading a PNG off a stream, against the JDK's own reader on the same bytes.
 *
 * Each PNG is written here at five by five, an odd width, with one row per filter type, so a filter's left edge and a
 * row's last byte both count.
 */
class PngStreamTest {
  @Test
  fun `every format the reader takes lands the samples and color the JDK reads`() {
    for (format in FORMATS) {
      val png = png(format, chunks = listOf(CICP_BT2020_PQ))
      val read = withClue("$format") { decodedPng(ByteArrayInputStream(png)).shouldNotBeNull() }
      val image = ImageIO.read(ByteArrayInputStream(png))
      withClue("$format") {
        read.size shouldBe Size(WIDTH, HEIGHT)
        read.samples.texels() shouldBe image.storedSamples().shouldNotBeNull().texels()
        read.color shouldBe pictureColorFromDecodedPng(png, image.colorModel.numColorComponents)
        if (format.colorType == RGB) read.color.shouldNotBeNull()
      }
      (read.samples is StoredSamples.Rgba16) shouldBe (format.depth == 16)
    }
  }

  @Test
  fun `the byte array form reads what the stream form reads`() {
    val png = png(FORMATS.last())
    decodedPng(png).shouldNotBeNull().samples.texels() shouldBe
      decodedPng(ByteArrayInputStream(png)).shouldNotBeNull().samples.texels()
    decodedPng(png).shouldNotBeNull().color.shouldBeNull()
  }

  @Test
  fun `a stream that hands out one byte a read decodes the same`() {
    for (format in FORMATS) {
      val png = png(format, idatBytes = 7)
      val trickled =
        object : FilterInputStream(ByteArrayInputStream(png)) {
          override fun read(
            into: ByteArray,
            offset: Int,
            length: Int,
          ): Int = super.read(into, offset, minOf(length, 1))
        }
      withClue("$format") {
        decodedPng(trickled).shouldNotBeNull().samples.texels() shouldBe
          decodedPng(png).shouldNotBeNull().samples.texels()
      }
    }
  }

  @Test
  fun `the stream is read to its end and never asked for more than one bounded read`() {
    val wide = Format(RGB_ALPHA, 16)
    val png = png(wide, width = 4001, height = 37, chunks = listOf(chunk("zTXt", ByteArray(3 * PNG_READ_BYTES))))
    val counting = CountingStream(ByteArrayInputStream(png))

    decodedPng(counting).shouldNotBeNull().size shouldBe Size(4001, 37)

    counting.largest shouldBeLessThanOrEqual PNG_READ_BYTES
    counting.ended shouldBe true
  }

  @Test
  fun `a stream that ends early or holds another row length has no picture`() {
    val format = Format(RGB, 8)
    val png = png(format)
    for (kept in listOf(0, 7, 20, 40, png.size - 45)) {
      withClue("cut to $kept bytes") { decodedPng(png.copyOf(kept)).shouldBeNull() }
    }
    withClue("a row short") { decodedPng(png(format, rows = HEIGHT - 1)).shouldBeNull() }
    withClue("a filter the format does not name") { decodedPng(png(format, filters = listOf(5))).shouldBeNull() }
  }

  @Test
  fun `a picture stored another way than the reader takes has none`() {
    decodedPng(png(Format(PALETTE, 8), chunks = listOf(chunk("PLTE", ByteArray(6))))).shouldBeNull()
    decodedPng(png(Format(GREY, 4))).shouldBeNull()
    decodedPng(png(Format(RGB, 8), interlace = 1)).shouldBeNull()
    decodedPng(png(Format(RGB, 8), chunks = listOf(chunk("tRNS", ByteArray(6))))).shouldBeNull()
    decodedPng(ByteArray(64)).shouldBeNull()
  }

  private class Format(
    val colorType: Int,
    val depth: Int,
  ) {
    val channels: Int = CHANNELS.getValue(colorType)

    override fun toString(): String = "color type $colorType at $depth bits"
  }

  private class CountingStream(
    source: InputStream,
  ) : FilterInputStream(source) {
    var largest = 0
    var ended = false

    override fun read(
      into: ByteArray,
      offset: Int,
      length: Int,
    ): Int {
      largest = maxOf(largest, length)
      return super.read(into, offset, length).also { if (it < 0) ended = true }
    }
  }

  private fun StoredSamples.texels(): List<Int> =
    when (this) {
      is StoredSamples.Argb -> argb.toList()
      is StoredSamples.Rgba16 -> rgba.map { it.toInt() }
    }

  // A PNG of [format] whose samples change from byte to byte, each row filtered by the next of [filters], its data
  // split into IDAT chunks of [idatBytes], with [chunks] between its header and its data. [rows] is how many rows the
  // data holds, which the header's [height] need not match.
  private fun png(
    format: Format,
    width: Int = WIDTH,
    height: Int = HEIGHT,
    rows: Int = height,
    filters: List<Int> = listOf(0, 1, 2, 3, 4),
    idatBytes: Int = Int.MAX_VALUE,
    interlace: Int = 0,
    chunks: List<ByteArray> = emptyList(),
  ): ByteArray {
    val texelBytes = format.channels * maxOf(1, format.depth / 8)
    val rowBytes = width * texelBytes
    val raw = List(rows) { y -> ByteArray(rowBytes) { x -> (x * 37 + y * 101 + x * y).toByte() } }
    val filtered = ByteArrayOutputStream()
    raw.forEachIndexed { y, row ->
      val filter = filters[y % filters.size]
      filtered.write(filter)
      filtered.write(filteredRow(filter, row, raw.getOrNull(y - 1) ?: ByteArray(rowBytes), texelBytes))
    }
    val deflated = ByteArrayOutputStream()
    DeflaterOutputStream(deflated, Deflater()).use { it.write(filtered.toByteArray()) }
    val header =
      int(width) + int(height) + byteArrayOf(format.depth.toByte(), format.colorType.toByte(), 0, 0, interlace.toByte())
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    out.write(chunk("IHDR", header))
    chunks.forEach(out::write)
    deflated
      .toByteArray()
      .toList()
      .chunked(idatBytes)
      .forEach { out.write(chunk("IDAT", it.toByteArray())) }
    out.write(chunk("IEND", ByteArray(0)))
    return out.toByteArray()
  }

  private fun filteredRow(
    filter: Int,
    row: ByteArray,
    above: ByteArray,
    texelBytes: Int,
  ): ByteArray =
    ByteArray(row.size) { at ->
      val left = if (at >= texelBytes) row[at - texelBytes].toInt() and 0xFF else 0
      val up = above[at].toInt() and 0xFF
      val upLeft = if (at >= texelBytes) above[at - texelBytes].toInt() and 0xFF else 0
      val predicted =
        when (filter) {
          1 -> left
          2 -> up
          3 -> (left + up) / 2
          4 -> listOf(left, up, upLeft).minBy { abs(left + up - upLeft - it) }
          else -> 0
        }
      (row[at] - predicted).toByte()
    }

  private companion object {
    const val WIDTH = 5
    const val HEIGHT = 5
    const val GREY = 0
    const val RGB = 2
    const val PALETTE = 3
    const val GREY_ALPHA = 4
    const val RGB_ALPHA = 6
    val CHANNELS = mapOf(GREY to 1, RGB to 3, PALETTE to 1, GREY_ALPHA to 2, RGB_ALPHA to 4)
    val FORMATS =
      listOf(GREY, RGB, GREY_ALPHA, RGB_ALPHA).flatMap { type -> listOf(8, 16).map { Format(type, it) } }

    // BT.2020 primaries with the PQ transfer, the identity matrix and full range.
    val CICP_BT2020_PQ = chunk("cICP", byteArrayOf(9, 16, 0, 1))

    fun int(value: Int): ByteArray = ByteArray(4) { (value ushr (24 - 8 * it)).toByte() }

    fun chunk(
      type: String,
      data: ByteArray,
    ): ByteArray {
      val body = type.encodeToByteArray() + data
      val crc = CRC32().apply { update(body) }.value.toInt()
      return int(data.size) + body + int(crc)
    }
  }
}

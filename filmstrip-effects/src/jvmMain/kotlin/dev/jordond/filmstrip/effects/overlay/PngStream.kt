package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * A PNG as [streamedPng] reads it off a stream.
 *
 * @property size The picture's width and height.
 * @property samples Its texels as the PNG stores them, straight and unconverted.
 * @property colorChannels How many color channels it stores, one for grey and three for RGB, alpha not counted.
 * @property described A PNG of only the `IHDR`, `cICP` and `iCCP` chunks the stream carried ahead of its first
 * `IDAT`, each as it was written, which is all a read of the picture's color description looks at.
 */
internal class StreamedPng(
  val size: Size,
  val samples: StoredSamples,
  val colorChannels: Int,
  val described: ByteArray,
)

/**
 * Reads the PNG [stream] hands out, one row at a time, and leaves the stream at its end.
 *
 * The compressed picture is never gathered. Each row is inflated, unfiltered against the row before it and stored
 * straight into the [StoredSamples] handed back, so the only buffers of the picture's size are those samples. The
 * stream is asked for at most [PNG_READ_BYTES] bytes a read.
 *
 * A grey or RGB picture of eight or sixteen bits a sample, with or without alpha, is read. Eight bits come back as
 * [StoredSamples.Argb] and sixteen as [StoredSamples.Rgba16], a grey sample filling red, green and blue and a picture
 * without alpha fully opaque. No checksum is verified.
 *
 * @return The picture, or null for a stream that is not a PNG, is interlaced, holds a palette, a `tRNS` chunk or
 * samples under eight bits, ends early or does not inflate to the rows its header declares.
 */
internal fun streamedPng(stream: InputStream): StreamedPng? {
  val read =
    try {
      PngStream(stream).picture()
    } catch (unreadable: IOException) {
      null
    }
  try {
    val rest = ByteArray(PNG_READ_BYTES)
    while (stream.read(rest) >= 0) Unit
  } catch (closed: IOException) {
    return null
  }
  return read
}

private class PngStream(
  private val source: InputStream,
) {
  private val word = ByteArray(CHUNK_HEAD)

  fun picture(): StreamedPng? {
    if (!filled(word) || !word.contentEquals(SIGNATURE)) return null
    val described = ByteArrayOutputStream().apply { write(SIGNATURE) }
    if (!filled(word) || int(word, 0) != HEADER_BYTES || int(word, TYPE_AT) != IHDR) return null
    val layout = kept(described, HEADER_BYTES)?.let(::layoutOf) ?: return null
    while (true) {
      if (!filled(word)) return null
      val length = int(word, 0)
      if (length < 0 || length > Int.MAX_VALUE - CRC_BYTES) return null
      when (int(word, TYPE_AT)) {
        IDAT -> break
        TRNS, IEND -> return null
        CICP, ICCP -> kept(described, length) ?: return null
        else -> if (!skipped(length + CRC_BYTES)) return null
      }
    }
    described.write(END_CHUNK)
    val inflater = Inflater()
    val samples =
      try {
        layout.rows(InflaterInputStream(IdatRun(int(word, 0)), inflater, PNG_READ_BYTES))
      } finally {
        inflater.end()
      } ?: return null
    return StreamedPng(layout.size, samples, layout.colorChannels, described.toByteArray())
  }

  // The chunk whose head is in [word], written to [described] whole, with its [length] bytes of data handed back.
  private fun kept(
    described: ByteArrayOutputStream,
    length: Int,
  ): ByteArray? {
    val body = bytes(length + CRC_BYTES) ?: return null
    described.write(word)
    described.write(body)
    return body.copyOf(length)
  }

  private fun filled(into: ByteArray): Boolean = source.readNBytes(into, 0, into.size) == into.size

  // The next [count] bytes, gathered a bounded read at a time, or null when the stream ends first.
  private fun bytes(count: Int): ByteArray? {
    val gathered = ByteArrayOutputStream()
    val part = ByteArray(minOf(count, PNG_READ_BYTES))
    var left = count
    while (left > 0) {
      val read = source.read(part, 0, minOf(left, part.size))
      if (read < 0) return null
      gathered.write(part, 0, read)
      left -= read
    }
    return gathered.toByteArray()
  }

  // Reads past the next [count] bytes a bounded read at a time, or gives false when the stream ends first.
  private fun skipped(count: Int): Boolean {
    val part = ByteArray(minOf(count, PNG_READ_BYTES))
    var left = count
    while (left > 0) {
      val read = source.read(part, 0, minOf(left, part.size))
      if (read < 0) return false
      left -= read
    }
    return true
  }

  // The data of every IDAT chunk from the one whose head was just read up to the first chunk of another type.
  private inner class IdatRun(
    private var left: Int,
  ) : InputStream() {
    private var ended = false
    private val one = ByteArray(1)

    override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and BYTE

    override fun read(
      into: ByteArray,
      offset: Int,
      length: Int,
    ): Int {
      while (left == 0 && !ended) {
        if (!skipped(CRC_BYTES) || !filled(word)) throw EOFException()
        left = int(word, 0)
        if (left < 0) throw EOFException()
        ended = int(word, TYPE_AT) != IDAT
      }
      if (ended) return -1
      val read = source.read(into, offset, minOf(length, left, PNG_READ_BYTES))
      if (read < 0) throw EOFException()
      left -= read
      return read
    }
  }
}

// How a PNG's rows are laid out, as its IHDR declares them.
private class PngLayout(
  val size: Size,
  val colorChannels: Int,
  val alpha: Boolean,
  val deep: Boolean,
) {
  private val sampleBytes = if (deep) 2 else 1
  private val texelBytes = (colorChannels + if (alpha) 1 else 0) * sampleBytes

  // Every row inflated out of [inflated], unfiltered and stored, or null when a row is short or names no filter.
  fun rows(inflated: InputStream): StoredSamples? {
    val width = size.width
    val rowBytes = width.toLong() * texelBytes
    val stored = size.width.toLong() * size.height * (if (deep) RGBA else 1)
    if (rowBytes > Int.MAX_VALUE || stored > Int.MAX_VALUE) return null
    val argb = if (deep) null else IntArray(stored.toInt())
    val rgba = if (deep) ShortArray(stored.toInt()) else null
    var row = ByteArray(rowBytes.toInt())
    var above = ByteArray(rowBytes.toInt())
    for (y in 0 until size.height) {
      val filter = inflated.read()
      if (inflated.readNBytes(row, 0, row.size) != row.size || !unfiltered(filter, row, above)) return null
      if (argb != null) storeArgb(row, argb, y * width) else storeRgba(row, checkNotNull(rgba), y * width * RGBA)
      above = row.also { row = above }
    }
    return argb?.let { StoredSamples.Argb(it) } ?: StoredSamples.Rgba16(checkNotNull(rgba))
  }

  private fun unfiltered(
    filter: Int,
    row: ByteArray,
    above: ByteArray,
  ): Boolean {
    if (filter !in FILTER_NONE..FILTER_PAETH) return false
    if (filter == FILTER_NONE) return true
    for (at in row.indices) {
      val left = if (at >= texelBytes) row[at - texelBytes].toInt() and BYTE else 0
      val up = above[at].toInt() and BYTE
      val predicted =
        when (filter) {
          FILTER_SUB -> left
          FILTER_UP -> up
          FILTER_AVERAGE -> (left + up) / 2
          else -> paeth(left, up, if (at >= texelBytes) above[at - texelBytes].toInt() and BYTE else 0)
        }
      row[at] = (row[at] + predicted).toByte()
    }
    return true
  }

  private fun paeth(
    left: Int,
    up: Int,
    upLeft: Int,
  ): Int {
    val estimate = left + up - upLeft
    val toLeft = kotlin.math.abs(estimate - left)
    val toUp = kotlin.math.abs(estimate - up)
    val toUpLeft = kotlin.math.abs(estimate - upLeft)
    return if (toLeft <= toUp && toLeft <= toUpLeft) {
      left
    } else if (toUp <= toUpLeft) {
      up
    } else {
      upLeft
    }
  }

  private fun storeArgb(
    row: ByteArray,
    argb: IntArray,
    start: Int,
  ) {
    for (x in 0 until size.width) {
      val at = x * texelBytes
      val red = row[at].toInt() and BYTE
      val green = if (colorChannels == 1) red else row[at + 1].toInt() and BYTE
      val blue = if (colorChannels == 1) red else row[at + 2].toInt() and BYTE
      val opacity = if (alpha) row[at + colorChannels].toInt() and BYTE else BYTE
      argb[start + x] = (opacity shl ALPHA_SHIFT) or (red shl RED_SHIFT) or (green shl GREEN_SHIFT) or blue
    }
  }

  private fun storeRgba(
    row: ByteArray,
    rgba: ShortArray,
    start: Int,
  ) {
    fun sample(at: Int): Short = ((row[at].toInt() and BYTE shl BYTE_BITS) or (row[at + 1].toInt() and BYTE)).toShort()
    for (x in 0 until size.width) {
      val at = x * texelBytes
      val to = start + x * RGBA
      for (channel in 0 until RGBA - 1) {
        rgba[to + channel] = sample(at + (if (colorChannels == 1) 0 else channel) * 2)
      }
      rgba[to + RGBA - 1] = if (alpha) sample(at + colorChannels * 2) else OPAQUE_WIDE
    }
  }
}

// The layout an IHDR's thirteen bytes declare, or null for one this reader does not read.
private fun layoutOf(header: ByteArray): PngLayout? {
  val width = int(header, 0)
  val height = int(header, WIDTH_BYTES)
  val depth = header[DEPTH_AT].toInt()
  val plain =
    header[DEPTH_AT + 2].toInt() == 0 && header[DEPTH_AT + 3].toInt() == 0 && header[DEPTH_AT + 4].toInt() == 0
  if (width <= 0 || height <= 0 || !plain || (depth != BYTE_BITS && depth != BYTE_BITS * 2)) return null
  val deep = depth != BYTE_BITS
  return when (header[DEPTH_AT + 1].toInt()) {
    GREY -> PngLayout(Size(width, height), 1, alpha = false, deep)
    RGB -> PngLayout(Size(width, height), RGBA - 1, alpha = false, deep)
    GREY_ALPHA -> PngLayout(Size(width, height), 1, alpha = true, deep)
    RGB_ALPHA -> PngLayout(Size(width, height), RGBA - 1, alpha = true, deep)
    else -> null
  }
}

private fun int(
  bytes: ByteArray,
  at: Int,
): Int =
  (bytes[at].toInt() and BYTE shl 24) or (bytes[at + 1].toInt() and BYTE shl 16) or
    (bytes[at + 2].toInt() and BYTE shl 8) or (bytes[at + 3].toInt() and BYTE)

private fun type(name: String): Int = name.fold(0) { code, char -> (code shl BYTE_BITS) or char.code }

/**
 * The most bytes [streamedPng] asks its stream for in one read.
 */
internal const val PNG_READ_BYTES = 1 shl 16

private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

// An empty IEND chunk with its checksum.
private val END_CHUNK =
  byteArrayOf(0, 0, 0, 0, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
private val IHDR = type("IHDR")
private val IDAT = type("IDAT")
private val IEND = type("IEND")
private val TRNS = type("tRNS")
private val CICP = type("cICP")
private val ICCP = type("iCCP")
private const val CHUNK_HEAD = 8
private const val TYPE_AT = 4
private const val CRC_BYTES = 4
private const val HEADER_BYTES = 13
private const val WIDTH_BYTES = 4
private const val DEPTH_AT = 8
private const val GREY = 0
private const val RGB = 2
private const val GREY_ALPHA = 4
private const val RGB_ALPHA = 6
private const val FILTER_NONE = 0
private const val FILTER_SUB = 1
private const val FILTER_UP = 2
private const val FILTER_AVERAGE = 3
private const val FILTER_PAETH = 4
private const val RGBA = 4
private const val BYTE = 0xFF
private const val BYTE_BITS = 8
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val ALPHA_SHIFT = 24
private const val OPAQUE_WIDE: Short = -1

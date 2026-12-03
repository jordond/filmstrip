package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.geometry.Size
import kotlin.math.roundToInt

public object OverlayPixels {
  public const val ENCODED_TOLERANCE: Float = 6f

  public fun sourceOver(
    under: Int,
    over: Int,
    opacity: Float,
  ): Int = (under + opacity * (over - under)).roundToInt()

  public fun hdrSourceOver(
    background: FloatArray,
    overlay: ArgbColor,
    alpha: Float,
  ): FloatArray = hdrSourceOver(background, authoredHdrNits(overlay), alpha)

  public fun hdrSourceOver(
    background: FloatArray,
    overlay: FloatArray,
    alpha: Float,
  ): FloatArray = FloatArray(3) { alpha * overlay[it] + (1f - alpha) * background[it] }

  public fun pngOf(
    size: Size,
    argb: Int,
    profile: ByteArray? = null,
    color: PngColor? = null,
  ): ByteArray {
    require(profile == null || profile.size >= ICC_HEADER_BYTES) {
      "An ICC profile needs its $ICC_HEADER_BYTES byte header, but this one is only ${profile?.size} bytes."
    }
    val grey = profile != null && profile.decodeToString(COLOR_SPACE_OFFSET, COLOR_SPACE_OFFSET + 4) == "GRAY"
    val channels = listOf(argb shr RED_SHIFT, argb shr GREEN_SHIFT, argb, argb ushr ALPHA_SHIFT).map { it and BYTE }
    require(!grey || (channels[0] == channels[1] && channels[1] == channels[2])) {
      "A grey PNG needs matching red, green and blue."
    }
    val texel = (if (grey) listOf(channels[0], channels[3]) else channels).map { it.toByte() }
    return png(size, if (grey) GREY_ALPHA else RGBA, EIGHT_BITS, texel, colorChunks(profile, color))
  }

  public fun twoFrameGifOf(
    size: Size,
    first: Int,
    second: Int,
  ): ByteArray {
    val screen = int16LittleEndian(size.width) + int16LittleEndian(size.height)
    val palette =
      listOf(first, second).flatMap { argb ->
        listOf(argb shr RED_SHIFT, argb shr GREEN_SHIFT, argb).map { (it and BYTE).toByte() }
      }
    val frames =
      listOf(0, 1).flatMap { index ->
        val delay = int16LittleEndian(GIF_FRAME_CENTISECONDS)
        val control = byteArrayOf(0x21, 0xF9.toByte(), 4, 0) + delay + byteArrayOf(0, 0)
        val descriptor = byteArrayOf(0x2C, 0, 0, 0, 0) + screen + byteArrayOf(0)
        val codes = lzwOfOneIndex(index, size.width * size.height)
        (control + descriptor + byteArrayOf(GIF_LZW_WIDTH.toByte()) + gifBlocks(codes)).toList()
      }
    return "GIF89a".encodeToByteArray() +
      screen +
      byteArrayOf(0x80.toByte(), 0, 0) +
      palette.toByteArray() +
      frames.toByteArray() +
      byteArrayOf(0x3B)
  }

  private fun lzwOfOneIndex(
    index: Int,
    count: Int,
  ): ByteArray {
    val clear = 1 shl GIF_LZW_WIDTH
    val codes = List(count) { listOf(clear, index) }.flatten() + (clear + 1)
    val bytes = ByteArray((codes.size * (GIF_LZW_WIDTH + 1) + 7) / 8)
    codes.forEachIndexed { position, code ->
      for (bit in 0..GIF_LZW_WIDTH) {
        if ((code shr bit) and 1 == 1) {
          val at = position * (GIF_LZW_WIDTH + 1) + bit
          bytes[at / 8] = (bytes[at / 8].toInt() or (1 shl (at % 8))).toByte()
        }
      }
    }
    return bytes
  }

  private fun gifBlocks(bytes: ByteArray): ByteArray {
    val blocks =
      bytes.toList().chunked(GIF_BLOCK_BYTES).flatMap { block -> listOf(block.size.toByte()) + block }
    return blocks.toByteArray() + byteArrayOf(0)
  }

  public fun sixteenBitPngOf(
    size: Size,
    texel: List<Int>,
    color: PngColor? = null,
  ): ByteArray {
    require(texel.size == 4 && texel.all { it in 0..SIXTEEN_BIT_MAX }) {
      "A sixteen-bit texel needs four samples from 0 to $SIXTEEN_BIT_MAX, but got $texel."
    }
    val bytes = texel.flatMap { listOf((it ushr 8).toByte(), it.toByte()) }
    return png(size, RGBA, SIXTEEN_BITS, bytes, colorChunks(profile = null, color))
  }

  private fun png(
    size: Size,
    colorType: Byte,
    bitDepth: Byte,
    texel: List<Byte>,
    colorChunks: ByteArray,
  ): ByteArray {
    val stride = size.width * texel.size + 1
    val rows = ByteArray(stride * size.height)
    for (index in rows.indices) {
      val column = index % stride - 1
      rows[index] = if (column < 0) 0 else texel[column % texel.size]
    }

    val header = int32(size.width) + int32(size.height) + byteArrayOf(bitDepth, colorType, 0, 0, 0)
    return byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
      chunk("IHDR", header) +
      colorChunks +
      chunk("IDAT", zlibStored(rows)) +
      chunk("IEND", ByteArray(0))
  }

  private fun colorChunks(
    profile: ByteArray?,
    color: PngColor?,
  ): ByteArray {
    val chunks =
      listOfNotNull(
        color?.cicp?.let {
          chunk(
            "cICP",
            byteArrayOf(it.primaries.toByte(), it.transfer.toByte(), it.matrix.toByte(), if (it.fullRange) 1 else 0),
          )
        },
        profile?.let { chunk("iCCP", PROFILE_NAME.encodeToByteArray() + byteArrayOf(0, 0) + zlibStored(it)) },
        color?.srgbIntent?.let { chunk("sRGB", byteArrayOf(it.toByte())) },
        color?.gamma?.let { chunk("gAMA", int32(it)) },
        color?.chromaticities?.let {
          chunk("cHRM", it.values.fold(ByteArray(0)) { bytes, value -> bytes + int32(value) })
        },
      )
    return chunks.fold(ByteArray(0)) { bytes, chunk -> bytes + chunk }
  }

  internal fun zlibStored(bytes: ByteArray): ByteArray {
    var zlib = byteArrayOf(0x78, 0x01)
    var from = 0
    do {
      val to = minOf(bytes.size, from + MAX_STORED_BLOCK)
      val length = to - from
      val last: Byte = if (to == bytes.size) 1 else 0
      zlib += byteArrayOf(last) + int16LittleEndian(length) + int16LittleEndian(length.inv() and MAX_STORED_BLOCK)
      zlib += bytes.copyOfRange(from, to)
      from = to
    } while (from < bytes.size)
    return zlib + int32(adler32(bytes))
  }

  internal fun chunk(
    type: String,
    data: ByteArray,
  ): ByteArray {
    val typed = type.encodeToByteArray() + data
    return int32(data.size) + typed + int32(crc32(typed))
  }

  private fun int32(value: Int): ByteArray =
    byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte())

  private fun int16LittleEndian(value: Int): ByteArray = byteArrayOf(value.toByte(), (value ushr 8).toByte())

  private fun crc32(bytes: ByteArray): Int {
    var crc = -1
    for (byte in bytes) {
      crc = crc xor (byte.toInt() and BYTE)
      repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xEDB88320.toInt() else crc ushr 1 }
    }
    return crc.inv()
  }

  private fun adler32(bytes: ByteArray): Int {
    var a = 1
    var b = 0
    for (byte in bytes) {
      a = (a + (byte.toInt() and BYTE)) % ADLER_MODULUS
      b = (b + a) % ADLER_MODULUS
    }
    return (b shl 16) or a
  }

  private const val RGBA: Byte = 6
  private const val GREY_ALPHA: Byte = 4
  private const val EIGHT_BITS: Byte = 8
  private const val SIXTEEN_BITS: Byte = 16
  private const val SIXTEEN_BIT_MAX = 0xFFFF
  private const val COLOR_SPACE_OFFSET = 16
  private const val ICC_HEADER_BYTES = 128
  private const val PROFILE_NAME = "ICC profile"
  private const val RED_SHIFT = 16
  private const val GREEN_SHIFT = 8
  private const val ALPHA_SHIFT = 24
  private const val BYTE = 0xFF
  private const val ADLER_MODULUS = 65521
  private const val GIF_FRAME_CENTISECONDS = 4
  private const val GIF_LZW_WIDTH = 2
  private const val GIF_BLOCK_BYTES = 255
  private const val MAX_STORED_BLOCK = 0xFFFF
}

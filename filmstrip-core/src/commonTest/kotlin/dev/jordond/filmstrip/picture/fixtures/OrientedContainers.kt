package dev.jordond.filmstrip.picture.fixtures

import dev.jordond.filmstrip.picture.bytes.ascii

internal fun exifBlock(
  value: Int,
  little: Boolean = false,
  type: Int = TIFF_SHORT_TYPE,
  big: Boolean = false,
): ByteArray = tiffWith(null, Triple(256, 3, 64), Triple(EXIF_ORIENTATION_TAG, type, value), little = little, big = big)

internal const val EXIF_VALUE_END = 8 + 2 + 2 * 12 - 2

internal fun pngWithExif(
  block: ByteArray,
  afterImageData: Boolean = false,
): ByteArray {
  val chunk = bytes { pngChunk("eXIf", block) }
  return if (afterImageData) png(afterImageData = chunk) else png(chunk)
}

internal const val PNG_EXIF_AT = 8 + 25

internal fun webpWithExif(
  block: ByteArray,
  flagged: Boolean = true,
  riffSize: Long? = null,
): ByteArray {
  val chunks =
    bytes {
      webpChunk("VP8X", ByteArray(10).also { if (flagged) it[0] = 0x08 })
      webpChunk("VP8L", ByteArray(5))
      webpChunk("EXIF", block)
    }
  return bytes {
    ascii("RIFF")
    u32(riffSize ?: (4L + chunks.size), little = true)
    ascii("WEBP")
    raw(chunks)
  }
}

internal fun heifOriented(
  turns: Int?,
  axis: Int?,
  mirrorFirst: Boolean = false,
  fileType: ByteArray = ftyp("avif", "mif1"),
): ByteArray {
  val ispe = fullBox("ispe", 0, 0, ByteArray(8))
  val irot = turns?.let { box("irot", byteArrayOf(it.toByte())) }
  val imir = axis?.let { box("imir", byteArrayOf(it.toByte())) }
  val transforms = if (mirrorFirst) listOf(imir, irot) else listOf(irot, imir)
  return heifItems(listOf(ispe) + transforms.filterNotNull(), fileType = fileType)
}

internal fun jxlCodestream(
  orientation: Int?,
  small: Boolean = false,
  allDefault: Boolean = false,
): ByteArray {
  val bits = JxlBits()
  bits.write(if (small) 1 else 0, 1)
  if (small) {
    bits.write(4, 5)
    bits.write(1, 3)
  } else {
    bits.write(1, 2).write(1000, 13)
    bits.write(0, 3)
    bits.write(2, 2).write(70_000, 18)
  }
  bits.write(if (allDefault) 1 else 0, 1)
  if (!allDefault) {
    bits.write(if (orientation != null) 1 else 0, 1)
    orientation?.let { bits.write(it - 1, 3) }
    bits.write(0b1011, 4)
  }
  return byteArrayOf(0xFF.toByte(), 0x0A) + bits.toByteArray() + ByteArray(8) { 0x5A }
}

internal fun jxlBoxed(
  codestream: ByteArray,
  splitAt: Int? = null,
): ByteArray {
  val boxes =
    if (splitAt == null) {
      box("jxlc", codestream)
    } else {
      box("jxlp", bytes { u32(0) }, codestream.copyOfRange(0, splitAt)) +
        box("jxll", byteArrayOf(5)) +
        box("jxlp", bytes { u32(0x80000001L) }, codestream.copyOfRange(splitAt, codestream.size))
    }
  return jxlOpening() + boxes
}

internal fun jxlOpening(): ByteArray =
  byteArrayOf(0, 0, 0, 0x0C) + asciiBytes("JXL ") + byteArrayOf(0x0D, 0x0A, 0x87.toByte(), 0x0A) + ftyp("jxl ", "jxl ")

internal class JxlBits {
  private val bits = mutableListOf<Int>()

  fun write(
    value: Int,
    count: Int,
  ): JxlBits = apply { for (bit in 0 until count) bits += (value ushr bit) and 1 }

  fun toByteArray(): ByteArray =
    ByteArray((bits.size + 7) / 8) { index ->
      (0 until 8).sumOf { bit -> (bits.getOrElse(index * 8 + bit) { 0 }) shl bit }.toByte()
    }
}

internal const val EXIF_ORIENTATION_TAG = 274
internal const val TIFF_SHORT_TYPE = 3

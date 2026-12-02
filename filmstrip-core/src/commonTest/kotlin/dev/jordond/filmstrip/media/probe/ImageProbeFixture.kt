package dev.jordond.filmstrip.media.probe

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.imageMediaInfoOf
import kotlin.io.encoding.Base64
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal val IMAGE_PROBE_SIZE: Size = Size(64, 40)

internal val IMAGE_PROBE_DURATION: Duration = 5.seconds

internal fun expectedImageInfo(format: String): MediaInfo =
  imageMediaInfoOf(
    codedSize = IMAGE_PROBE_SIZE,
    exifOrientation = EXIF_ORIENTATION_NORMAL,
    format = format,
    duration = IMAGE_PROBE_DURATION,
  )

internal const val ROTATED_IMAGE_PROBE_ORIENTATION: Int = 6

internal const val MIRRORED_IMAGE_PROBE_ORIENTATION: Int = 5

internal fun expectedRotatedImageInfo(
  format: String,
  orientation: Int = ROTATED_IMAGE_PROBE_ORIENTATION,
): MediaInfo =
  imageMediaInfoOf(
    codedSize = IMAGE_PROBE_SIZE,
    exifOrientation = orientation,
    format = format,
    duration = IMAGE_PROBE_DURATION,
  )

internal fun imageProbeBytes(): ByteArray {
  val width = IMAGE_PROBE_SIZE.width
  val height = IMAGE_PROBE_SIZE.height
  val rowBytes = (width * BYTES_PER_PIXEL + ROW_ALIGNMENT - 1) / ROW_ALIGNMENT * ROW_ALIGNMENT
  val pixels = rowBytes * height
  val file = ByteArray(HEADER_BYTES + pixels)

  file[0] = 'B'.code.toByte()
  file[1] = 'M'.code.toByte()
  file.putInt(2, file.size)
  file.putInt(BITMAP_DATA_OFFSET, HEADER_BYTES)
  file.putInt(FILE_HEADER_BYTES, INFO_HEADER_BYTES)
  file.putInt(FILE_HEADER_BYTES + 4, width)
  file.putInt(FILE_HEADER_BYTES + 8, height)
  file.putShort(FILE_HEADER_BYTES + 12, 1)
  file.putShort(FILE_HEADER_BYTES + 14, BYTES_PER_PIXEL * BITS_PER_BYTE)
  file.putInt(FILE_HEADER_BYTES + 20, pixels)

  for (index in HEADER_BYTES until file.size) file[index] = GREY

  return file
}

internal fun rotatedImageProbeBytes(
  orientation: Int = ROTATED_IMAGE_PROBE_ORIENTATION,
  bigEndian: Boolean = true,
): ByteArray {
  val baseline = baselineJpeg()

  return baseline.copyOfRange(0, SOI_BYTES) +
    exifSegment(orientation, bigEndian) +
    baseline.copyOfRange(SOI_BYTES, baseline.size)
}

private fun exifSegment(
  orientation: Int,
  bigEndian: Boolean,
): ByteArray {
  val segment = ByteArray(SEGMENT_BYTES)

  segment.putShort(0, APP1_MARKER, bigEndian = true)
  segment.putShort(MARKER_BYTES, SEGMENT_BYTES - MARKER_BYTES, bigEndian = true)
  EXIF_IDENTIFIER.copyInto(segment, IDENTIFIER_OFFSET)

  segment.putShort(TIFF_OFFSET, if (bigEndian) MOTOROLA else INTEL, bigEndian = true)
  segment.putShort(TIFF_OFFSET + 2, TIFF_MAGIC, bigEndian)
  segment.putInt(TIFF_OFFSET + 4, TIFF_HEADER_BYTES, bigEndian)

  segment.putShort(DIRECTORY_OFFSET, 1, bigEndian)
  segment.putShort(ENTRY_OFFSET, ORIENTATION_TAG, bigEndian)
  segment.putShort(ENTRY_OFFSET + 2, TYPE_SHORT, bigEndian)
  segment.putInt(ENTRY_OFFSET + 4, 1, bigEndian)
  segment.putShort(ENTRY_OFFSET + 8, orientation, bigEndian)

  return segment
}

private fun baselineJpeg(): ByteArray = Base64.decode(BASELINE_JPEG.filterNot(Char::isWhitespace))

private fun ByteArray.putInt(
  offset: Int,
  value: Int,
  bigEndian: Boolean = false,
) = put(offset, value, 4, bigEndian)

private fun ByteArray.putShort(
  offset: Int,
  value: Int,
  bigEndian: Boolean = false,
) = put(offset, value, 2, bigEndian)

private fun ByteArray.put(
  offset: Int,
  value: Int,
  width: Int,
  bigEndian: Boolean,
) {
  for (byte in 0 until width) {
    val shift = if (bigEndian) width - 1 - byte else byte
    this[offset + byte] = (value shr (shift * BITS_PER_BYTE)).toByte()
  }
}

private const val FILE_HEADER_BYTES = 14
private const val INFO_HEADER_BYTES = 40
private const val HEADER_BYTES = FILE_HEADER_BYTES + INFO_HEADER_BYTES
private const val BITMAP_DATA_OFFSET = 10
private const val BYTES_PER_PIXEL = 3
private const val ROW_ALIGNMENT = 4
private const val BITS_PER_BYTE = 8
private const val GREY: Byte = 0x7F

private const val SOI_BYTES = 2

private val EXIF_IDENTIFIER = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0x00, 0x00)

private const val APP1_MARKER = 0xFFE1
private const val SEGMENT_BYTES = 36
private const val MARKER_BYTES = 2
private const val IDENTIFIER_OFFSET = 4
private const val TIFF_OFFSET = 10
private const val DIRECTORY_OFFSET = 18
private const val ENTRY_OFFSET = 20

private const val MOTOROLA = 0x4D4D
private const val INTEL = 0x4949
private const val TIFF_MAGIC = 42
private const val TIFF_HEADER_BYTES = 8
private const val ORIENTATION_TAG = 0x0112
private const val TYPE_SHORT = 3

private val BASELINE_JPEG =
  """
  /9j/2wBDAFA3PEY8MlBGQUZaVVBfeMiCeG5uePWvuZHI////////////////////////////////////////////////////
  2wBDAVVaWnhpeOuCguv/////////////////////////////////////////////////////////////////////////wAAR
  CAAoAEADASIAAhEBAxEB/8QAFAABAAAAAAAAAAAAAAAAAAAAAP/EABYQAQEBAAAAAAAAAAAAAAAAAAABMf/EABUBAQEAAAAA
  AAAAAAAAAAAAAAAB/8QAFBEBAAAAAAAAAAAAAAAAAAAAAP/aAAwDAQACEQMRAD8ATCYTCYKTCYTCYBMJhMJgEwmEwmATCYTC
  YBMJhMJgEwmEwmATCYTCYBMJgATCYAEwmABMJgA//9k=
  """.trimIndent()

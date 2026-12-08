package dev.jordond.filmstrip.picture

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.MalformedPicture
import dev.jordond.filmstrip.picture.bytes.ascii
import dev.jordond.filmstrip.picture.bytes.fourcc
import dev.jordond.filmstrip.picture.bytes.malformed
import dev.jordond.filmstrip.picture.heif.META
import dev.jordond.filmstrip.picture.png.PNG_SIGNATURE

/**
 * A picture container the readers in core know how to step through, told apart by its opening bytes.
 */
@InternalFilmstripApi
public enum class PictureContainer {
  Jpeg,
  Png,
  Webp,
  Tiff,
  JxlCodestream,
  JxlBoxed,
  Heif,
  Gif,
}

/**
 * The container [bytes] open as, or null for a picture none of the readers in core step through.
 *
 * Every reader in core classifies a picture this way, so a picture is one container whichever of them reads it.
 */
@InternalFilmstripApi
public fun pictureContainerOf(bytes: ByteArray): PictureContainer? = ByteView(bytes, bytes.size).container()

internal suspend fun PictureWalk.container(): PictureContainer? = containerOf { at, bytes -> matches(at, bytes) }

internal fun ByteView.container(): PictureContainer? = containerOf { at, bytes -> matches(at.toInt(), bytes) }

private inline fun containerOf(opensWith: (at: Long, signature: ByteArray) -> Boolean): PictureContainer? =
  when {
    opensWith(0, JPEG_SIGNATURE) -> PictureContainer.Jpeg
    opensWith(0, PNG_SIGNATURE) -> PictureContainer.Png
    opensWith(0, RIFF_TAG) && opensWith(8, WEBP_TAG) -> PictureContainer.Webp
    TIFF_ORDERS.any { opensWith(0, it) } -> PictureContainer.Tiff
    opensWith(0, JXL_CODESTREAM) -> PictureContainer.JxlCodestream
    opensWith(0, JXL_CONTAINER) -> PictureContainer.JxlBoxed
    opensWith(4, FILE_TYPE) -> PictureContainer.Heif
    GIF_SIGNATURES.any { opensWith(0, it) } -> PictureContainer.Gif
    else -> null
  }

internal suspend inline fun PictureWalk.forEachJpegSegment(visit: (marker: Int, dataStart: Long, end: Long) -> Unit) {
  var pos = 2L
  while (true) {
    if (u8(pos) != 0xFF) malformed()
    while (u8(pos) == 0xFF) pos++
    val marker = u8(pos++)
    if (marker == JPEG_SOS || marker == JPEG_EOI) return
    if (marker in JPEG_RST0..JPEG_RST7 || marker == JPEG_TEM) continue
    val length = u16(pos)
    if (length < 2) malformed()
    val end = minOf(pos + length, size)
    visit(marker, pos + 2, end)
    pos = end
  }
}

internal class TiffDirectory(
  val little: Boolean,
  val big: Boolean,
  val first: Long,
  val count: Long,
  val end: Long,
) {
  val entrySize: Int get() = if (big) BIG_TIFF_ENTRY else CLASSIC_TIFF_ENTRY

  fun valueAt(entry: Long): Long = entry + if (big) 12 else 8
}

internal suspend fun PictureWalk.tiffDirectory(
  base: Long,
  end: Long,
): TiffDirectory {
  val little =
    when {
      matches(base, LITTLE_ENDIAN, end) -> true
      matches(base, BIG_ENDIAN, end) -> false
      else -> malformed()
    }
  val big =
    when (u16(base + 2, little, end)) {
      CLASSIC_TIFF -> false
      BIG_TIFF -> true
      else -> malformed()
    }
  if (big && u16(base + 4, little, end) != BIG_OFFSET_SIZE) malformed()
  val offset = if (big) u64(base + 8, little, end) else u32(base + 4, little, end)
  if (offset > end - base) malformed()
  val directory = base + offset
  val count = if (big) u64(directory, little, end) else u16(directory, little, end).toLong()
  return TiffDirectory(little, big, directory + if (big) 8 else 2, count, end)
}

internal suspend inline fun PictureWalk.forEachTiffEntry(
  directory: TiffDirectory,
  visit: (tag: Int, entry: Long) -> Unit,
) {
  var entry = directory.first
  var remaining = directory.count
  while (remaining-- > 0) {
    visit(u16(entry, directory.little, directory.end), entry)
    entry += directory.entrySize
  }
}

internal suspend fun PictureWalk.topLevelBox(
  pos: Long,
  cutShort: Boolean = false,
): Pair<Long, Int> {
  val declared = u32(pos)
  val header = if (declared == 1L) LARGE_BOX_HEADER else BOX_HEADER
  val length =
    when (declared) {
      0L -> size - pos
      1L -> u64(pos + 8)
      else -> declared
    }
  if (length < header) malformed()
  if (length > size - pos && !cutShort) malformed()
  return (if (length > size - pos) size else pos + length) to header
}

internal suspend fun PictureWalk.heifMeta(): ByteView? {
  var pos = 0L
  while (pos < size) {
    val (end, _) = topLevelBox(pos)
    if (u32(pos + 4).toInt() == META) return block(pos, end - pos)
    pos = end
  }
  return null
}

internal suspend fun PictureWalk.jxlCodestreamHead(
  container: PictureContainer,
  count: Int = JXL_HEADER_BYTES,
): ByteView {
  if (container == PictureContainer.JxlCodestream) return block(0, minOf(size, count.toLong()))
  val head = ByteArray(minOf(size, count.toLong()).toInt())
  var gathered = 0
  var pos = 0L
  while (pos < size && gathered < head.size) {
    val (end, header) = topLevelBox(pos, cutShort = true)
    val start =
      when (u32(pos + 4).toInt()) {
        JXLC -> pos + header
        JXLP -> pos + header + 4
        else -> end
      }
    if (start < end) {
      val taken = minOf(end - start, (head.size - gathered).toLong()).toInt()
      block(start, taken.toLong()).bytes.copyInto(head, gathered, 0, taken)
      gathered += taken
    }
    pos = end
  }
  return ByteView(head, gathered)
}

internal suspend fun PictureWalk.riffEnd(): Long = minOf(RIFF_CHUNK_HEADER + u32(4, little = true), size)

internal const val JXL_HEADER_BYTES: Int = 64

internal val JXL_METADATA_BYTES: Int = JXL_MAX_EXTRA_CHANNELS * JXL_EXTRA_CHANNEL_BYTES

internal const val RIFF_CHUNK_HEADER: Long = 8L

internal const val WEBP_FIRST_CHUNK: Long = 12L

internal val WEBP_VP8X: Int = fourcc("VP8X")

private val JPEG_SIGNATURE = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
private val RIFF_TAG = ascii("RIFF")
private val WEBP_TAG = ascii("WEBP")
private val FILE_TYPE = ascii("ftyp")
private val GIF_SIGNATURES = listOf(ascii("GIF87a"), ascii("GIF89a"))
private val TIFF_ORDERS = listOf("II*\u0000", "MM\u0000*", "II+\u0000", "MM\u0000+").map(::ascii)
private val LITTLE_ENDIAN = ascii("II")
private val BIG_ENDIAN = ascii("MM")
internal val JXL_CODESTREAM: ByteArray = byteArrayOf(0xFF.toByte(), 0x0A)
private val JXL_CONTAINER = byteArrayOf(0, 0, 0, 0x0C) + ascii("JXL ") + byteArrayOf(0x0D, 0x0A, 0x87.toByte(), 0x0A)
private val JXLC = fourcc("jxlc")
private val JXLP = fourcc("jxlp")

private const val JPEG_SOS = 0xDA
private const val JPEG_EOI = 0xD9
private const val JPEG_RST0 = 0xD0
private const val JPEG_RST7 = 0xD7
private const val JPEG_TEM = 0x01
private const val CLASSIC_TIFF = 42
private const val BIG_TIFF = 43
private const val BIG_OFFSET_SIZE = 8
private const val CLASSIC_TIFF_ENTRY = 12
private const val BIG_TIFF_ENTRY = 20
private const val BOX_HEADER = 8
private const val LARGE_BOX_HEADER = 16

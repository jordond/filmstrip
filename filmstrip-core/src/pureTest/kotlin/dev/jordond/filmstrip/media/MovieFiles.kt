package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.test.MovieBoxes.ascii
import dev.jordond.filmstrip.test.MovieBoxes.box
import dev.jordond.filmstrip.test.MovieBoxes.fullBox
import dev.jordond.filmstrip.test.MovieBoxes.handler
import dev.jordond.filmstrip.test.MovieBoxes.mediaHeader
import dev.jordond.filmstrip.test.MovieBoxes.u32
import dev.jordond.filmstrip.test.MovieBoxes.u64
import kotlin.time.Duration

internal fun movieFile(
  children: ByteArray,
  ahead: ByteArray = ByteArray(0),
): ByteArray = FTYP + ahead + box("moov", children)

internal fun editList(vararg entries: Pair<Long, Long>): ByteArray {
  val rows =
    entries.fold(ByteArray(0)) { all, (duration, mediaTime) ->
      all + u32(duration) + u32(mediaTime) +
        u32(RATE_ONE)
    }
  return box("edts", fullBox("elst", 0, u32(entries.size.toLong()) + rows))
}

internal suspend fun durationOf(file: ByteArray): Duration? =
  movieDurationOf(file.size.toLong()) { start, count ->
    file.copyOfRange(start.toInt(), minOf(file.size, start.toInt() + count))
  }

internal fun pasp(
  horizontal: Long,
  vertical: Long,
): ByteArray = box("pasp", u32(horizontal) + u32(vertical))

internal fun sizedTrackHeader(
  version: Int,
  width: Long,
  height: Long,
  id: Long = 1,
): ByteArray {
  val times =
    if (version == 1) {
      u64(0) + u64(0) + u32(id) + u32(0) + u64(1000)
    } else {
      u32(0) + u32(0) + u32(id) + u32(0) + u32(1000)
    }
  val rest =
    ByteArray(8) + u16(0) + u16(0) + u16(0x0100) + u16(0) + ByteArray(36) + u32(width shl 16) + u32(height shl 16)
  return fullBox("tkhd", version, times + rest, flags = 3)
}

internal fun videoTrackOf(
  header: ByteArray,
  vararg entryChildren: ByteArray,
  media: String = "vide",
): ByteArray {
  val entry = box("avc1", ByteArray(VISUAL_ENTRY_BYTES) + entryChildren.fold(ByteArray(0)) { all, one -> all + one })
  val table = box("stbl", box("stsd", u32(0) + u32(1) + entry))
  return box("trak", header + box("mdia", mediaHeader(1000, 1000) + handler(media) + box("minf", table)))
}

internal fun movieWithBrands(
  children: ByteArray,
  vararg brands: String,
): ByteArray =
  box("ftyp", ascii("isom") + u32(512) + brands.fold(ByteArray(0)) { all, one -> all + ascii(one) }) +
    box("moov", children)

private const val VISUAL_ENTRY_BYTES = 78

internal val FTYP = box("ftyp", ascii("isom") + u32(0) + ascii("isom"))

internal const val RATE_ONE = 0x00010000L

private fun u16(value: Int): ByteArray = byteArrayOf((value shr 8).toByte(), value.toByte())

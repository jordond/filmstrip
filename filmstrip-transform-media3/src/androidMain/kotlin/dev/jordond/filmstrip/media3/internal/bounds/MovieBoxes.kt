package dev.jordond.filmstrip.media3.internal.bounds

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.container.Mp4Box
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.mp4.BoxParser
import androidx.media3.extractor.mp4.Track

@UnstableApi
internal class MovieBoxes(
  private val hiddenHandler: Int,
) {
  var hidden = false
    private set
  var hiddenUs = C.TIME_UNSET
    private set
  var pieceEnd = 0L
    private set
  var pieceLoaded = false
    private set
  private var typed = false
  private var quickTime = false
  private var header: Mp4Box.LeafBox? = null
  private var end = UNKNOWN
  private var nextChild = UNKNOWN
  private var tables: HiddenTables? = null
  private val scratch = ParsableByteArray(TABLE_HEAD_BYTES)

  fun clear() {
    hidden = false
    hiddenUs = C.TIME_UNSET
    pieceEnd = 0
    pieceLoaded = false
    tables = null
    typed = false
    quickTime = false
    header = null
    end = UNKNOWN
    nextChild = UNKNOWN
  }

  fun freeAt(input: ExtractorInput): Long? {
    val tables = tables ?: return null
    val at = input.position
    if (at >= tables.end) {
      this.tables = null
      return null
    }
    val to = tables.pieceEnd(at, input, scratch)
    tables.lengthUs?.let { hiddenUs = maxOf(hiddenUs, it) }
    pieceEnd = minOf(to, at + MAX_FREE_SIZE)
    pieceLoaded = tables.loads
    return pieceEnd - at
  }

  fun boxAt(input: ExtractorInput): MovieBox? {
    val start = input.position
    val head = input.peeked(Mp4Box.HEADER_SIZE)
    if (head.limit() < Mp4Box.HEADER_SIZE) return null
    var size = head.readUnsignedInt()
    val type = head.readInt()
    var headerSize = Mp4Box.HEADER_SIZE
    if (size == Mp4Box.DEFINES_LARGE_SIZE.toLong()) {
      val large = input.peeked(Mp4Box.LONG_HEADER_SIZE)
      if (large.limit() < Mp4Box.LONG_HEADER_SIZE) return null
      large.position = Mp4Box.HEADER_SIZE
      size = large.readLong()
      headerSize = Mp4Box.LONG_HEADER_SIZE
    }
    val boxEnd = if (size >= headerSize && size <= Long.MAX_VALUE - start) start + size else UNKNOWN
    val box = MovieBox(type, start, headerSize, boxEnd)
    if (boxEnd == UNKNOWN) return box
    when {
      type == Mp4Box.TYPE_ftyp && end == UNKNOWN -> {
        box.window = input.peeked(minOf(size, WINDOW_BYTES).toInt())
      }
      start == nextChild && type == Mp4Box.TYPE_mvhd && headerSize == Mp4Box.HEADER_SIZE && size <= WINDOW_BYTES -> {
        box.window = input.peeked(size.toInt()).takeIf { it.limit().toLong() == size }
      }
      start == nextChild && type == Mp4Box.TYPE_trak && boxEnd <= end && input.holds(boxEnd) -> {
        box.tables = header?.let { tablesOf(input, box, it) }
      }
    }
    return box
  }

  fun enter(box: MovieBox): Boolean {
    if (end == UNKNOWN) {
      when (box.type) {
        Mp4Box.TYPE_ftyp -> {
          typed = true
          quickTime = box.window?.namesQuickTime() ?: false
        }
        Mp4Box.TYPE_mdat -> {
          if (!typed) quickTime = true
        }
        Mp4Box.TYPE_moov -> {
          if (box.end != UNKNOWN) {
            end = box.end
            nextChild = box.start + box.headerSize
          }
        }
      }
      return false
    }
    if (box.start != nextChild) return false
    nextChild = if (box.end <= end) box.end else UNKNOWN
    if (box.type == Mp4Box.TYPE_mvhd && header == null) {
      header = box.window?.let { Mp4Box.LeafBox(Mp4Box.TYPE_mvhd, it) }
    }
    val tables = box.tables ?: return false
    hidden = true
    this.tables = tables
    pieceEnd = tables.from
    pieceLoaded = false
    return true
  }

  private fun tablesOf(
    input: ExtractorInput,
    box: MovieBox,
    movieHeader: Mp4Box.LeafBox,
  ): HiddenTables? {
    val size = box.end - box.start
    val head = TrackHead(PeekWindow(input, minOf(size, WINDOW_BYTES).toInt()), size, hiddenHandler)
    input.resetPeekPosition()
    val trak =
      try {
        head.read(box.headerSize)
      } finally {
        input.resetPeekPosition()
      } ?: return null
    if (head.tablesAt == head.tablesEnd) return null
    val track =
      try {
        BoxParser.parseTrak(trak, movieHeader, C.TIME_UNSET, null, false, quickTime)
      } catch (malformed: ParserException) {
        null
      } catch (malformed: RuntimeException) {
        null
      } ?: return null
    if (MimeTypes.getTrackType(track.format.sampleMimeType) != track.type) return null
    if (track.timescale == 0L || !track.format.framesPcm()) return null
    val lengthUs = track.lengthUs() ?: return null
    val ends = listOf(head.tablesEnd, head.minfEnd, head.mediaEnd, size).map { box.start + it }
    return HiddenTables(box.start + head.tablesAt, ends, track, lengthUs)
  }
}

internal class MovieBox(
  val type: Int,
  val start: Long,
  val headerSize: Int,
  val end: Long,
) {
  var window: ParsableByteArray? = null
  var tables: HiddenTables? = null
}

@UnstableApi
private class PeekWindow(
  private val input: ExtractorInput,
  capacity: Int,
) {
  val data = ByteArray(capacity)
  private var limit = 0

  fun reaches(end: Long): Boolean {
    if (end > data.size) return false
    while (limit < end) {
      val read = input.peek(data, limit, end.toInt() - limit)
      if (read == C.RESULT_END_OF_INPUT) return false
      limit += read
    }
    return true
  }

  fun intAt(at: Long): Int =
    (0 until Int.SIZE_BYTES).fold(0) { value, index ->
      (value shl Byte.SIZE_BITS) or
        (data[at.toInt() + index].toInt() and BYTE_MASK)
    }

  private companion object {
    const val BYTE_MASK = 0xff
  }
}

@UnstableApi
private class TrackHead(
  private val window: PeekWindow,
  private val size: Long,
  private val handler: Int,
) {
  private val trak = Mp4Box.ContainerBox(Mp4Box.TYPE_trak, size)
  var mediaEnd = UNKNOWN
    private set
  var minfEnd = UNKNOWN
    private set
  var tablesAt = 0L
    private set
  var tablesEnd = 0L
    private set

  fun read(headerSize: Int): Mp4Box.ContainerBox? {
    readInto(trak, headerSize.toLong(), size, depth = 0)
    val editsKnown = mediaEnd == size || trak.getContainerBoxOfType(Mp4Box.TYPE_edts) != null
    return trak.takeIf { tablesEnd != 0L && editsKnown }
  }

  private fun readInto(
    parent: Mp4Box.ContainerBox,
    from: Long,
    to: Long,
    depth: Int,
  ): Boolean {
    if (depth > SAMPLE_TABLE_DEPTH) return false
    var at = from
    while (at < to) {
      if (!window.reaches(at + Mp4Box.HEADER_SIZE)) {
        if (parent.type == Mp4Box.TYPE_stbl) startTables(at, to)
        return false
      }
      val end = at + window.intAt(at).toUInt().toLong()
      val type = window.intAt(at + Int.SIZE_BYTES)
      if (end < at + Mp4Box.HEADER_SIZE || end > to) return false
      when (type) {
        Mp4Box.TYPE_edts, Mp4Box.TYPE_mdia, Mp4Box.TYPE_minf, Mp4Box.TYPE_stbl, Mp4Box.TYPE_tref -> {
          val box = Mp4Box.ContainerBox(type, end)
          parent.add(box)
          if (type == Mp4Box.TYPE_mdia) mediaEnd = end
          if (type == Mp4Box.TYPE_minf) minfEnd = end
          if (!readInto(box, at + Mp4Box.HEADER_SIZE, end, depth + 1)) return false
        }
        Mp4Box.TYPE_tkhd, Mp4Box.TYPE_elst, Mp4Box.TYPE_mdhd, Mp4Box.TYPE_hdlr, Mp4Box.TYPE_stsd -> {
          if (!window.reaches(end)) return false
          if (type == Mp4Box.TYPE_hdlr && parent.type == Mp4Box.TYPE_mdia && !namesHandler(at, end)) return false
          parent.add(Mp4Box.LeafBox(type, ParsableByteArray(window.data.copyOfRange(at.toInt(), end.toInt()))))
        }
        Mp4Box.TYPE_moov, Mp4Box.TYPE_trak, Mp4Box.TYPE_meta, Mp4Box.TYPE_axte -> {
          return false
        }
        else -> {
          if (parent.type == Mp4Box.TYPE_stbl) return startTables(at, to)
        }
      }
      at = end
    }
    return parent.type != Mp4Box.TYPE_stbl || startTables(to, to)
  }

  private fun startTables(
    at: Long,
    to: Long,
  ): Boolean {
    tablesAt = at
    tablesEnd = to
    return false
  }

  private fun namesHandler(
    at: Long,
    end: Long,
  ): Boolean = at + HANDLER_AT + Int.SIZE_BYTES <= end && window.intAt(at + HANDLER_AT) == handler

  private companion object {
    const val SAMPLE_TABLE_DEPTH = 3
    const val HANDLER_AT = 16
  }
}

private fun Track.lengthUs(): Long? {
  val length =
    when {
      editListDurations != null || mediaDurationUs == C.TIME_UNSET -> durationUs
      durationUs == C.TIME_UNSET -> mediaDurationUs
      mediaDurationUs < durationUs - movieTickUs() -> C.TIME_UNSET
      else -> mediaDurationUs
    }
  return length.takeIf { it != C.TIME_UNSET }
}

private fun Format.framesPcm(): Boolean {
  if (sampleMimeType != MimeTypes.AUDIO_RAW) return true
  return try {
    Util.getPcmFrameSize(pcmEncoding, channelCount) > 0
  } catch (unknown: IllegalArgumentException) {
    false
  }
}

private fun Track.movieTickUs(): Long = (C.MICROS_PER_SECOND + movieTimescale - 1) / movieTimescale

private fun ParsableByteArray.namesQuickTime(): Boolean {
  position = Mp4Box.HEADER_SIZE
  if (bytesLeft() < Int.SIZE_BYTES) return false
  if (readInt() == QUICKTIME_BRAND) return true
  if (bytesLeft() < Int.SIZE_BYTES) return false
  skipBytes(Int.SIZE_BYTES)
  while (bytesLeft() >= Int.SIZE_BYTES) {
    if (readInt() == QUICKTIME_BRAND) return true
  }
  return false
}

private fun ExtractorInput.holds(end: Long): Boolean = length == C.LENGTH_UNSET.toLong() || end <= length

private fun ExtractorInput.peeked(length: Int): ParsableByteArray {
  val bytes = ByteArray(length)
  var size = 0
  resetPeekPosition()
  try {
    while (size < length) {
      val read = peek(bytes, size, length - size)
      if (read == C.RESULT_END_OF_INPUT) break
      size += read
    }
  } finally {
    resetPeekPosition()
  }
  return ParsableByteArray(bytes, size)
}

private const val UNKNOWN = -1L
private const val WINDOW_BYTES = 16L * 1024
private const val MAX_FREE_SIZE = 0xFFFF_FFFFL
private const val QUICKTIME_BRAND = 0x71742020

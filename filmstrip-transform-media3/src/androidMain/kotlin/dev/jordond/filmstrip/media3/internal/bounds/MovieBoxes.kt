package dev.jordond.filmstrip.media3.internal.bounds

import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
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
  private var typed = false
  private var quickTime = false
  private var header: Mp4Box.LeafBox? = null
  private var end = UNKNOWN
  private var nextChild = UNKNOWN

  fun clear() {
    hidden = false
    hiddenUs = C.TIME_UNSET
    typed = false
    quickTime = false
    header = null
    end = UNKNOWN
    nextChild = UNKNOWN
  }

  fun boxAt(input: ExtractorInput): MovieBox? {
    val start = input.position
    val head = input.peeked(Mp4Box.LONG_HEADER_SIZE)
    if (head.limit() < Mp4Box.HEADER_SIZE) return null
    var size = head.readUnsignedInt()
    val type = head.readInt()
    var headerSize = Mp4Box.HEADER_SIZE
    if (size == Mp4Box.DEFINES_LARGE_SIZE.toLong()) {
      if (head.bytesLeft() < Long.SIZE_BYTES) return null
      size = head.readLong()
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
        box.hiddenUs = header?.let { hiddenUsOf(input.peeked(minOf(size, WINDOW_BYTES).toInt()), box, it) }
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
    val us = box.hiddenUs ?: return false
    hidden = true
    hiddenUs = maxOf(hiddenUs, us)
    return true
  }

  private fun hiddenUsOf(
    window: ParsableByteArray,
    box: MovieBox,
    movieHeader: Mp4Box.LeafBox,
  ): Long? {
    val trak = TrackHead(window, box.end - box.start, hiddenHandler).read(box.headerSize) ?: return null
    return try {
      BoxParser.parseTrak(trak, movieHeader, C.TIME_UNSET, null, false, quickTime)?.lengthUs()
    } catch (malformed: ParserException) {
      null
    } catch (malformed: RuntimeException) {
      null
    }
  }
}

internal class MovieBox(
  val type: Int,
  val start: Long,
  val headerSize: Int,
  val end: Long,
) {
  var window: ParsableByteArray? = null
  var hiddenUs: Long? = null
}

@UnstableApi
private class TrackHead(
  private val window: ParsableByteArray,
  private val size: Long,
  private val handler: Int,
) {
  private val trak = Mp4Box.ContainerBox(Mp4Box.TYPE_trak, size)
  private var mediaEnd = UNKNOWN
  private var holdsSamples = false

  fun read(headerSize: Int): Mp4Box.ContainerBox? {
    readInto(trak, headerSize.toLong(), size)
    val editsKnown = mediaEnd == size || trak.getContainerBoxOfType(Mp4Box.TYPE_edts) != null
    return trak.takeIf { holdsSamples && editsKnown }
  }

  private fun readInto(
    parent: Mp4Box.ContainerBox,
    from: Long,
    to: Long,
  ): Boolean {
    var at = from
    while (at < to) {
      if (at + Mp4Box.HEADER_SIZE > window.limit()) return false
      window.position = at.toInt()
      val end = at + window.readUnsignedInt()
      val type = window.readInt()
      if (end < at + Mp4Box.HEADER_SIZE || end > to) return false
      when (type) {
        Mp4Box.TYPE_edts, Mp4Box.TYPE_mdia, Mp4Box.TYPE_minf, Mp4Box.TYPE_stbl -> {
          val box = Mp4Box.ContainerBox(type, end)
          parent.add(box)
          if (type == Mp4Box.TYPE_mdia) mediaEnd = end
          if (!readInto(box, at + Mp4Box.HEADER_SIZE, end)) return false
        }
        Mp4Box.TYPE_tkhd, Mp4Box.TYPE_elst, Mp4Box.TYPE_mdhd, Mp4Box.TYPE_hdlr, Mp4Box.TYPE_stsd -> {
          if (end > window.limit()) return false
          if (type == Mp4Box.TYPE_hdlr && parent.type == Mp4Box.TYPE_mdia && !namesHandler(at, end)) return false
          parent.add(Mp4Box.LeafBox(type, ParsableByteArray(window.data.copyOfRange(at.toInt(), end.toInt()))))
        }
        Mp4Box.TYPE_stts -> {
          holdsSamples = startsWithSamples(at, end)
          return false
        }
      }
      at = end
    }
    return true
  }

  private fun namesHandler(
    at: Long,
    end: Long,
  ): Boolean = intAt(at + HANDLER_AT, end) == handler

  private fun startsWithSamples(
    at: Long,
    end: Long,
  ): Boolean = (intAt(at + RUNS_AT, end) ?: 0) != 0 && (intAt(at + FIRST_RUN_AT, end) ?: 0) != 0

  private fun intAt(
    at: Long,
    end: Long,
  ): Int? {
    if (at + Int.SIZE_BYTES > minOf(end, window.limit().toLong())) return null
    window.position = at.toInt()
    return window.readInt()
  }

  private companion object {
    const val HANDLER_AT = 16
    const val RUNS_AT = 12
    const val FIRST_RUN_AT = 16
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
private const val QUICKTIME_BRAND = 0x71742020

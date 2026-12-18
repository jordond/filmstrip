package dev.jordond.filmstrip.media3.internal.bounds

import androidx.media3.common.C
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.container.Mp4Box
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.mp4.Track

@UnstableApi
internal class HiddenTables(
  val from: Long,
  private val to: Long,
  val end: Long,
  private val track: Track,
  private val trackUs: Long,
) {
  var lengthUs: Long? = null
    private set
  var loads = false
    private set
  private var covered = from
  private var runs: Boolean? = null
  private var sizes: Long? = null
  private var compactSizes: Long? = null
  private var chunks: Long? = null
  private var longChunks: Long? = null
  private var offsets = false
  private var firstOffset: Long? = null
  private var firstSync: Long? = null

  fun pieceEnd(
    at: Long,
    input: ExtractorInput,
    scratch: ParsableByteArray,
  ): Long {
    if (at < covered) return covered
    if (at < to) {
      covered = at + tableAt(at, input, scratch)
      if (covered >= to) decide()
      return covered
    }
    decide()
    loads = false
    covered = end
    return covered
  }

  private fun tableAt(
    at: Long,
    input: ExtractorInput,
    scratch: ParsableByteArray,
  ): Long {
    input.peekHead(scratch, Mp4Box.HEADER_SIZE)
    if (scratch.limit() < Mp4Box.HEADER_SIZE) throw KeptVisible()
    var size = scratch.readUnsignedInt()
    val type = scratch.readInt()
    if (size == Mp4Box.DEFINES_LARGE_SIZE.toLong()) {
      input.peekHead(scratch, Mp4Box.LONG_HEADER_SIZE)
      if (scratch.limit() < Mp4Box.LONG_HEADER_SIZE) throw KeptVisible()
      scratch.position = Mp4Box.HEADER_SIZE
      size = scratch.readLong()
    }
    val body = scratch.position
    if (size < body || size > to - at) throw KeptVisible()
    loads = type in LOADED_TABLES
    if (loads) input.peekHead(scratch, minOf(size, TABLE_HEAD_BYTES.toLong()).toInt())
    when (type) {
      Mp4Box.TYPE_stts -> runs = runs ?: scratch.startsRuns(body)
      Mp4Box.TYPE_stsz -> sizes = sizes ?: scratch.countAt(body)
      Mp4Box.TYPE_stz2 -> compactSizes = compactSizes ?: scratch.countAt(body)
      Mp4Box.TYPE_stco -> chunks = chunks ?: scratch.entriesAt(body)
      Mp4Box.TYPE_co64 -> longChunks = longChunks ?: scratch.entriesAt(body)
      Mp4Box.TYPE_ctts -> if (!offsets) readOffsets(scratch, body)
      Mp4Box.TYPE_stss -> firstSync = firstSync ?: scratch.firstSyncAt(body)
    }
    return size
  }

  private fun readOffsets(
    scratch: ParsableByteArray,
    body: Int,
  ) {
    offsets = true
    val entries = scratch.uintAt(body + ENTRIES_AT) ?: return
    firstOffset =
      when {
        entries == 0L -> 0L
        scratch
          .uintAt(
            body + FIRST_AT,
          ).positive() -> scratch.uintAt(body + FIRST_AT + Int.SIZE_BYTES)?.toInt()?.toLong()
        else -> null
      }
  }

  private fun decide() {
    if (lengthUs != null) return
    val count = sizes ?: compactSizes ?: throw KeptVisible()
    val chunkCount = chunks ?: longChunks ?: throw KeptVisible()
    if (count == 0L || chunkCount == 0L || runs != true || !keepsSamples()) throw KeptVisible()
    lengthUs = trackUs
  }

  private fun keepsSamples(): Boolean {
    val durations = track.editListDurations ?: return true
    val times = track.editListMediaTimes ?: return false
    if (durations.length() == 1 && durations[0] == 0L) return true
    if ((firstSync ?: FIRST_SAMPLE) != FIRST_SAMPLE) return false
    val first = maxOf(0L, (if (offsets) firstOffset else 0L) ?: return false)
    return (0 until durations.length()).any { edit ->
      val time = times[edit]
      val length = Util.scaleLargeTimestamp(durations[edit], track.timescale, track.movieTimescale)
      time != EMPTY_EDIT && length > 0 && time <= Long.MAX_VALUE - length && time + length > first
    }
  }
}

internal class KeptVisible : RuntimeException()

internal const val TABLE_HEAD_BYTES = 2 * Mp4Box.LONG_HEADER_SIZE
private const val ENTRIES_AT = 4
private const val FIRST_AT = 8
private const val COUNT_AT = 8
private const val FIRST_SAMPLE = 1L
private const val UNREADABLE = -1L
private const val EMPTY_EDIT = -1L
private val LOADED_TABLES =
  setOf(
    Mp4Box.TYPE_stsd,
    Mp4Box.TYPE_stts,
    Mp4Box.TYPE_stss,
    Mp4Box.TYPE_ctts,
    Mp4Box.TYPE_stsc,
    Mp4Box.TYPE_stsz,
    Mp4Box.TYPE_stz2,
    Mp4Box.TYPE_stco,
    Mp4Box.TYPE_co64,
  )

private fun Long?.positive(): Boolean = this != null && this > 0

private fun ParsableByteArray.uintAt(at: Int): Long? {
  if (at + Int.SIZE_BYTES > limit()) return null
  position = at
  return readUnsignedInt()
}

private fun ParsableByteArray.startsRuns(body: Int): Boolean =
  uintAt(body + ENTRIES_AT).positive() && uintAt(body + FIRST_AT).positive()

private fun ParsableByteArray.countAt(body: Int): Long = uintAt(body + COUNT_AT) ?: throw KeptVisible()

private fun ParsableByteArray.entriesAt(body: Int): Long = uintAt(body + ENTRIES_AT) ?: throw KeptVisible()

private fun ParsableByteArray.firstSyncAt(body: Int): Long {
  val entries = uintAt(body + ENTRIES_AT) ?: return UNREADABLE
  if (entries == 0L) return FIRST_SAMPLE
  return uintAt(body + FIRST_AT) ?: UNREADABLE
}

private fun ExtractorInput.peekHead(
  scratch: ParsableByteArray,
  length: Int,
) {
  var size = 0
  resetPeekPosition()
  try {
    while (size < length) {
      val read = peek(scratch.data, size, length - size)
      if (read == C.RESULT_END_OF_INPUT) break
      size += read
    }
  } finally {
    resetPeekPosition()
  }
  scratch.reset(size)
}

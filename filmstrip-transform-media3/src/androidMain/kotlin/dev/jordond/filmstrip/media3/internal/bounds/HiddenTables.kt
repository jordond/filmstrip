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
  ends: List<Long>,
  private val track: Track,
  private val trackUs: Long,
) {
  val end: Long = ends.last()
  private val tablesEnd = ends.first()
  private val bounds = ends.toMutableList()
  var lengthUs: Long? = null
    private set
  var loads = false
    private set
  private var covered = from
  private val heads = mutableMapOf<Int, TableHead>()

  fun pieceEnd(
    at: Long,
    input: ExtractorInput,
    scratch: ParsableByteArray,
  ): Long {
    if (at < covered) return covered
    val tables = at < tablesEnd
    if (!tables) decide()
    bounds.removeAll { it <= at && it != tablesEnd }
    covered = at + boxAt(at, bounds.first { it > at }, tables, input, scratch)
    if (tables && covered >= tablesEnd) decide()
    return covered
  }

  private fun boxAt(
    at: Long,
    bound: Long,
    tables: Boolean,
    input: ExtractorInput,
    scratch: ParsableByteArray,
  ): Long {
    input.peekHead(scratch, Mp4Box.HEADER_SIZE)
    if (scratch.limit() < Mp4Box.HEADER_SIZE) throw KeptVisible()
    val size = scratch.readUnsignedInt()
    val type = scratch.readInt()
    if (size < Mp4Box.HEADER_SIZE || size > bound - at) throw KeptVisible()
    if (type == Mp4Box.TYPE_meta && !tables) return metaHeadAt(at, size, input, scratch)
    if (type in PLAIN_CONTAINERS) throw KeptVisible()
    loads = type in PLAIN_LEAVES
    if (loads && size > Int.MAX_VALUE) throw KeptVisible()
    if (tables && loads && type !in heads) {
      input.peekHead(scratch, minOf(size, TABLE_HEAD_BYTES.toLong()).toInt())
      heads[type] = TableHead(size, scratch)
    }
    return size
  }

  private fun metaHeadAt(
    at: Long,
    size: Long,
    input: ExtractorInput,
    scratch: ParsableByteArray,
  ): Long {
    loads = false
    if (size == Mp4Box.HEADER_SIZE.toLong()) return size
    input.peekHead(scratch, META_PEEK_BYTES)
    if (scratch.limit() < META_PEEK_BYTES || bounds.size > MAX_BOUNDS) throw KeptVisible()
    scratch.position = META_PEEK_BYTES - Int.SIZE_BYTES
    val head = if (scratch.readInt() == Mp4Box.TYPE_hdlr) Mp4Box.HEADER_SIZE else Mp4Box.FULL_HEADER_SIZE
    if (head >= size) throw KeptVisible()
    bounds += at + size
    bounds.sort()
    return head.toLong()
  }

  private fun decide() {
    if (lengthUs != null) return
    val samples = sampleCount()
    val times = heads[Mp4Box.TYPE_stts] ?: throw KeptVisible()
    val runs = times.entries(RUN_BYTES)
    if (samples == 0L || runs == 0L || times.whole(FIRST) == 0L) throw KeptVisible()
    times.whole(FIRST + 1)
    if (chunkCount() == 0L || !chunksStartWithSamples() || !keepsSamples()) throw KeptVisible()
    lengthUs = trackUs
  }

  private fun sampleCount(): Long {
    heads[Mp4Box.TYPE_stsz]?.let { sizes ->
      val fixed = sizes.whole(ENTRIES)
      val count = sizes.whole(FIRST)
      if (fixed == 0L) sizes.holds(SIZE_ENTRY_BYTES * count + Int.SIZE_BYTES)
      return count
    }
    val sizes = heads[Mp4Box.TYPE_stz2] ?: throw KeptVisible()
    val bits = sizes.whole(ENTRIES) and FIELD_SIZE_MASK
    val count = sizes.whole(FIRST)
    val bytes =
      when (bits) {
        Byte.SIZE_BITS.toLong() -> count
        Short.SIZE_BITS.toLong() -> count * Short.SIZE_BYTES
        else -> (count + 1) / 2
      }
    sizes.holds(bytes + Int.SIZE_BYTES)
    return count
  }

  private fun chunkCount(): Long {
    heads[Mp4Box.TYPE_stco]?.let { return it.entries(Int.SIZE_BYTES.toLong()) }
    return heads[Mp4Box.TYPE_co64]?.entries(Long.SIZE_BYTES.toLong()) ?: throw KeptVisible()
  }

  private fun chunksStartWithSamples(): Boolean {
    val chunks = heads[Mp4Box.TYPE_stsc] ?: return false
    chunks.entries(CHUNK_RUN_BYTES)
    return chunks.word(FIRST) == FIRST_CHUNK && chunks.whole(FIRST + 1) != 0L
  }

  private fun keepsSamples(): Boolean {
    val firstSync =
      heads[Mp4Box.TYPE_stss]?.let { syncs ->
        if (syncs.entries(Int.SIZE_BYTES.toLong()) ==
          0L
        ) {
          FIRST_SAMPLE
        } else {
          syncs.whole(FIRST)
        }
      }
    val firstOffset =
      heads[Mp4Box.TYPE_ctts]?.let { offsets ->
        when {
          offsets.entries(RUN_BYTES) == 0L -> 0L
          offsets.whole(FIRST) == 0L -> null
          else -> offsets.word(FIRST + 1)?.toInt()?.toLong()
        }
      }
    val durations = track.editListDurations ?: return true
    val times = track.editListMediaTimes ?: return false
    if (durations.length() == 1 && durations[0] == 0L) return true
    if ((firstSync ?: FIRST_SAMPLE) != FIRST_SAMPLE) return false
    val first = maxOf(0L, (if (heads.containsKey(Mp4Box.TYPE_ctts)) firstOffset else 0L) ?: return false)
    return (0 until durations.length()).any { edit ->
      val time = times[edit]
      val length = Util.scaleLargeTimestamp(durations[edit], track.timescale, track.movieTimescale)
      time != EMPTY_EDIT && length > 0 && time <= Long.MAX_VALUE - length && time + length > first
    }
  }
}

private class TableHead(
  private val size: Long,
  scratch: ParsableByteArray,
) {
  private val words =
    LongArray(WORDS) { index ->
      val at = Mp4Box.HEADER_SIZE + index * Int.SIZE_BYTES
      if (at + Int.SIZE_BYTES > scratch.limit()) {
        UNREAD
      } else {
        scratch.position = at
        scratch.readUnsignedInt()
      }
    }

  fun word(index: Int): Long? = words[index].takeIf { it != UNREAD }

  fun whole(index: Int): Long = word(index)?.takeIf { it <= Int.MAX_VALUE } ?: throw KeptVisible()

  fun entries(entryBytes: Long): Long = whole(ENTRIES).also { holds(it * entryBytes) }

  fun holds(bodyBytes: Long) {
    if (size < Mp4Box.FULL_HEADER_SIZE + Int.SIZE_BYTES + bodyBytes) throw KeptVisible()
  }
}

internal class KeptVisible : RuntimeException()

private const val WORDS = 4
private const val META_PEEK_BYTES = 2 * Mp4Box.HEADER_SIZE
private const val MAX_BOUNDS = 8
internal const val TABLE_HEAD_BYTES = Mp4Box.HEADER_SIZE + WORDS * Int.SIZE_BYTES
private const val UNREAD = -1L
private const val ENTRIES = 1
private const val FIRST = 2
private const val RUN_BYTES = 8L
private const val CHUNK_RUN_BYTES = 12L
private const val SIZE_ENTRY_BYTES = 4L
private const val FIELD_SIZE_MASK = 0xffL
private const val FIRST_CHUNK = 1L
private const val FIRST_SAMPLE = 1L
private const val EMPTY_EDIT = -1L
private val PLAIN_CONTAINERS =
  setOf(
    Mp4Box.TYPE_moov,
    Mp4Box.TYPE_trak,
    Mp4Box.TYPE_mdia,
    Mp4Box.TYPE_minf,
    Mp4Box.TYPE_stbl,
    Mp4Box.TYPE_edts,
    Mp4Box.TYPE_meta,
    Mp4Box.TYPE_axte,
    Mp4Box.TYPE_tref,
  )
private val PLAIN_LEAVES =
  setOf(
    Mp4Box.TYPE_mdhd,
    Mp4Box.TYPE_mvhd,
    Mp4Box.TYPE_hdlr,
    Mp4Box.TYPE_stsd,
    Mp4Box.TYPE_stts,
    Mp4Box.TYPE_stss,
    Mp4Box.TYPE_ctts,
    Mp4Box.TYPE_elst,
    Mp4Box.TYPE_stsc,
    Mp4Box.TYPE_stsz,
    Mp4Box.TYPE_stz2,
    Mp4Box.TYPE_stco,
    Mp4Box.TYPE_co64,
    Mp4Box.TYPE_tkhd,
    Mp4Box.TYPE_ftyp,
    Mp4Box.TYPE_udta,
    Mp4Box.TYPE_keys,
    Mp4Box.TYPE_ilst,
    Mp4Box.TYPE_chap,
    Mp4Box.TYPE_cdsc,
    Mp4Box.TYPE_rndr,
  )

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

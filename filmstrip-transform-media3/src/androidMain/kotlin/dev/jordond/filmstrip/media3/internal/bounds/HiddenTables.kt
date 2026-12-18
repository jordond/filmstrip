package dev.jordond.filmstrip.media3.internal.bounds

import androidx.media3.common.C
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4Box
import androidx.media3.extractor.ExtractorInput

@UnstableApi
internal class HiddenTables(
  val from: Long,
  private val to: Long,
  val end: Long,
  private val trackUs: Long,
) {
  var lengthUs: Long? = null
    private set
  private var covered = from
  private var runs: Boolean? = null
  private var sizes: Long? = null
  private var compactSizes: Long? = null

  fun pieceEnd(
    at: Long,
    input: ExtractorInput,
    scratch: ParsableByteArray,
  ): Long {
    if (at < covered) return covered
    if (at < to) covered = at + tableAt(at, input, scratch)
    if (covered >= to) {
      decide()
      covered = end
    }
    return covered
  }

  private fun tableAt(
    at: Long,
    input: ExtractorInput,
    scratch: ParsableByteArray,
  ): Long {
    input.peekHead(scratch)
    if (scratch.limit() < Mp4Box.HEADER_SIZE) throw KeptVisible()
    var size = scratch.readUnsignedInt()
    val type = scratch.readInt()
    if (size == Mp4Box.DEFINES_LARGE_SIZE.toLong()) {
      if (scratch.bytesLeft() < Long.SIZE_BYTES) throw KeptVisible()
      size = scratch.readLong()
    }
    val bodyAt = scratch.position
    if (size < bodyAt || size > to - at) throw KeptVisible()
    scratch.setLimit(minOf(scratch.limit().toLong(), size).toInt())
    when (type) {
      Mp4Box.TYPE_stts -> {
        if (runs ==
          null
        ) {
          runs = scratch.longAt(bodyAt + ENTRIES_AT).positive() && scratch.longAt(bodyAt + FIRST_AT).positive()
        }
      }
      Mp4Box.TYPE_stsz -> {
        if (sizes == null) sizes = scratch.longAt(bodyAt + COUNT_AT) ?: throw KeptVisible()
      }
      Mp4Box.TYPE_stz2 -> {
        if (compactSizes ==
          null
        ) {
          compactSizes = scratch.longAt(bodyAt + COUNT_AT) ?: throw KeptVisible()
        }
      }
    }
    return size
  }

  private fun decide() {
    if (lengthUs != null) return
    val count = sizes ?: compactSizes ?: throw KeptVisible()
    if (count == 0L || runs != true) throw KeptVisible()
    lengthUs = trackUs
  }

  private companion object {
    const val ENTRIES_AT = 4
    const val FIRST_AT = 8
    const val COUNT_AT = 8
  }
}

internal class KeptVisible : RuntimeException()

internal const val TABLE_HEAD_BYTES = 2 * Mp4Box.LONG_HEADER_SIZE

private fun Long?.positive(): Boolean = this != null && this > 0

private fun ParsableByteArray.longAt(at: Int): Long? {
  if (at + Int.SIZE_BYTES > limit()) return null
  position = at
  return readUnsignedInt()
}

private fun ExtractorInput.peekHead(scratch: ParsableByteArray) {
  var size = 0
  resetPeekPosition()
  try {
    while (size < TABLE_HEAD_BYTES) {
      val read = peek(scratch.data, size, TABLE_HEAD_BYTES - size)
      if (read == C.RESULT_END_OF_INPUT) break
      size += read
    }
  } finally {
    resetPeekPosition()
  }
  scratch.reset(size)
}

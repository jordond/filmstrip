package dev.jordond.filmstrip.picture.heif

import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.fourcc
import dev.jordond.filmstrip.picture.bytes.malformed

internal class Box(
  val type: Int,
  val start: Int,
  val end: Int,
  val at: Int,
)

internal fun ByteView.boxes(
  start: Int,
  end: Int,
): Sequence<Box> =
  sequence {
    val view = within(end)
    var pos = start
    while (pos < end) {
      val size = view.u32(pos)
      val header = if (size == 1L) 16 else 8
      val length =
        when (size) {
          0L -> (end - pos).toLong()
          1L -> view.u64(pos + 8)
          else -> size
        }
      if (length < header) malformed()
      val boxEnd = view.span(pos, length)
      yield(Box(view.u32(pos + 4).toInt(), pos + header, boxEnd, pos))
      pos = boxEnd
    }
  }

internal fun ByteView.itemId(
  at: Int,
  version: Int,
): Long = if (version == 0) u16(at).toLong() else u32(at)

internal fun ByteView.itemTypes(iinf: Box): Map<Long, Int> {
  val types = mutableMapOf<Long, Int>()
  for ((item, type) in itemEntries(iinf)) types.getOrPut(item) { type }
  return types
}

private fun ByteView.itemEntries(iinf: Box): Sequence<Pair<Long, Int>> {
  val countSize = if (u8(iinf.start) == 0) 2 else 4
  return boxes(iinf.start + 4 + countSize, iinf.end).mapNotNull { infe ->
    val entry = within(infe.end)
    val version = if (infe.type == INFE) entry.u8(infe.start) else 0
    if (version < 2) return@mapNotNull null
    val idSize = if (version == 2) 2 else 4
    val item = entry.itemId(infe.start + 4, if (version == 2) 0 else 1)
    item to entry.u32(infe.start + 4 + idSize + 2).toInt()
  }
}

internal fun codecOf(itemType: Int?): CodecKind =
  when (itemType) {
    HVC1, HEV1 -> CodecKind.Hevc
    AV01 -> CodecKind.Av1
    else -> CodecKind.Other
  }

internal fun ByteView.tilesOf(
  primary: Long,
  iref: Box,
): LongArray? = references(iref).firstOrNull { it.type == DIMG && it.from == primary }?.to

internal class Reference(
  val type: Int,
  val from: Long,
  val to: LongArray,
)

internal fun ByteView.references(iref: Box): Sequence<Reference> {
  val version = u8(iref.start)
  val idSize = if (version == 0) 2 else 4
  return boxes(iref.start + 4, iref.end).map { reference ->
    val box = within(reference.end)
    val from = box.itemId(reference.start, version)
    val count = box.u16(reference.start + idSize)
    box.span(reference.start + idSize + 2, count.toLong() * idSize)
    val to = LongArray(count) { box.itemId(reference.start + idSize + 2 + it * idSize, version) }
    Reference(reference.type, from, to)
  }
}

private val INFE = fourcc("infe")
private val HVC1 = fourcc("hvc1")
private val HEV1 = fourcc("hev1")
private val AV01 = fourcc("av01")
private val DIMG = fourcc("dimg")

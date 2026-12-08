package dev.jordond.filmstrip.media.remux

import kotlinx.io.Buffer
import kotlinx.io.EOFException
import kotlinx.io.RawSource
import kotlinx.io.Source
import kotlinx.io.readByteArray

internal const val MAX_EBML_ID_BYTES: Int = 4

internal const val MAX_EBML_SIZE_BYTES: Int = 8

internal const val MAX_EBML_DEPTH: Int = 16

internal const val UNKNOWN_SIZE: Long = -1

internal class EbmlReader(
  private val source: Source,
) {
  var position: Long = 0
    private set

  private var pushedId: Long = -1
  private var depth: Int = 0

  fun readId(): Long? {
    if (pushedId >= 0) return pushedId.also { pushedId = -1 }
    if (source.exhausted()) return null
    val first = byte()
    val length = first.countLeadingZeroBits() - 24 + 1
    if (first == 0 || length > MAX_EBML_ID_BYTES) malformedRemux("EBML id longer than $MAX_EBML_ID_BYTES bytes")
    var id = first.toLong()
    repeat(length - 1) { id = (id shl 8) or byte().toLong() }
    return id
  }

  fun pushBack(id: Long) {
    pushedId = id
  }

  fun readSize(): Long {
    val first = byte()
    if (first == 0) malformedRemux("EBML size longer than $MAX_EBML_SIZE_BYTES bytes")
    val length = first.countLeadingZeroBits() - 24 + 1
    var value = (first and (0xFF shr length)).toLong()
    repeat(length - 1) { value = (value shl 8) or byte().toLong() }
    return if (value == (1L shl (7 * length)) - 1) UNKNOWN_SIZE else value
  }

  fun readVint(): Pair<Long, Int> {
    val first = byte()
    if (first == 0) malformedRemux("EBML number longer than $MAX_EBML_SIZE_BYTES bytes")
    val length = first.countLeadingZeroBits() - 24 + 1
    var value = (first and (0xFF shr length)).toLong()
    repeat(length - 1) { value = (value shl 8) or byte().toLong() }
    return value to length
  }

  fun readUInt(size: Long): Long {
    if (size !in 0..8) malformedRemux("integer of $size bytes")
    var value = 0L
    repeat(size.toInt()) { value = (value shl 8) or byte().toLong() }
    return value
  }

  fun readSInt(size: Long): Long {
    val raw = readUInt(size)
    if (size == 0L || size == 8L) return raw
    val shift = 64 - 8 * size.toInt()
    return (raw shl shift) shr shift
  }

  fun readFloat(size: Long): Double =
    when (size) {
      0L -> 0.0
      4L -> Float.fromBits(readUInt(4).toInt()).toDouble()
      8L -> Double.fromBits(readUInt(8))
      else -> malformedRemux("float of $size bytes")
    }

  fun readBytes(size: Long): ByteArray {
    if (size < 0 || size > MAX_CODEC_PRIVATE) malformedRemux("element of $size bytes past $MAX_CODEC_PRIVATE")
    need(size)
    position += size
    return source.readByteArray(size.toInt())
  }

  fun readString(size: Long): String = readBytes(size).decodeToString().trimEnd('\u0000')

  fun skip(size: Long) {
    skipOrTruncated(source, size)
    position += size
  }

  fun byte(): Int {
    need(1)
    position++
    return source.readByte().toInt() and 0xFF
  }

  fun payload(size: Long): LimitedSource {
    val limited = LimitedSource(source, size)
    position += size
    return limited
  }

  fun enter() {
    if (++depth > MAX_EBML_DEPTH) malformedRemux("EBML nested deeper than $MAX_EBML_DEPTH")
  }

  fun leave() {
    depth--
  }

  inline fun master(
    size: Long,
    visit: (id: Long, size: Long) -> Unit,
  ) {
    if (size == UNKNOWN_SIZE) malformedRemux("unknown size on an element that needs one")
    val end = position + size
    enter()
    while (position < end) {
      val id = readId() ?: malformedRemux("truncated")
      val childSize = readSize()
      if (childSize == UNKNOWN_SIZE || position + childSize > end) malformedRemux("child past its parent")
      val childEnd = position + childSize
      visit(id, childSize)
      if (position > childEnd) malformedRemux("element read past its size")
      skip(childEnd - position)
    }
    leave()
  }

  private fun need(count: Long) {
    if (count > 0 && !source.request(count)) malformedRemux("truncated")
  }
}

internal class LimitedSource(
  private val source: Source,
  private var remaining: Long,
) : RawSource {
  override fun readAtMostTo(
    sink: Buffer,
    byteCount: Long,
  ): Long {
    if (remaining == 0L) return -1
    val read = source.readAtMostTo(sink, minOf(byteCount, remaining))
    if (read < 0) malformedRemux("truncated")
    remaining -= read
    return read
  }

  override fun close() {}

  fun drain() {
    skipOrTruncated(source, remaining)
    remaining = 0
  }
}

private fun skipOrTruncated(
  source: Source,
  count: Long,
) {
  try {
    source.skip(count)
  } catch (_: EOFException) {
    malformedRemux("truncated")
  }
}

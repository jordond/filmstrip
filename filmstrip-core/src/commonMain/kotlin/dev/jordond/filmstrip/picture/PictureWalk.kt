package dev.jordond.filmstrip.picture

import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.MalformedPicture
import dev.jordond.filmstrip.picture.bytes.malformed
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

internal typealias ByteRangeRead = suspend (start: Long, count: Int) -> ByteArray

internal interface PictureBytes {
  val size: Long

  suspend fun read(
    start: Long,
    count: Int,
  ): ByteArray
}

internal class ByteArrayPicture(
  private val bytes: ByteArray,
) : PictureBytes {
  override val size: Long get() = bytes.size.toLong()

  override suspend fun read(
    start: Long,
    count: Int,
  ): ByteArray = bytes.copyOfRange(start.toInt(), start.toInt() + count)
}

internal class RangedPicture(
  override val size: Long,
  private val read: ByteRangeRead,
) : PictureBytes {
  override suspend fun read(
    start: Long,
    count: Int,
  ): ByteArray = read.invoke(start, count)
}

internal class PictureWalk(
  private val picture: PictureBytes,
) {
  val size: Long = picture.size

  private var reads = 0
  private var bytesRead = 0L
  private var cached = ByteArray(0)
  private var cachedAt = 0L
  private var cachedLength = 0

  suspend fun matches(
    at: Long,
    expected: ByteArray,
    limit: Long = size,
  ): Boolean {
    if (at < 0 || minOf(limit, size) - at < expected.size) return false
    val view = load(at, expected.size)
    val offset = (at - cachedAt).toInt()
    return expected.indices.all { view.bytes[offset + it] == expected[it] }
  }

  suspend fun u8(
    at: Long,
    limit: Long = size,
  ): Int = field(at, 1, limit).let { (view, offset) -> view.u8(offset) }

  suspend fun u16(
    at: Long,
    little: Boolean = false,
    limit: Long = size,
  ): Int = field(at, 2, limit).let { (view, offset) -> view.u16(offset, little) }

  suspend fun u32(
    at: Long,
    little: Boolean = false,
    limit: Long = size,
  ): Long = field(at, 4, limit).let { (view, offset) -> view.u32(offset, little) }

  suspend fun u64(
    at: Long,
    little: Boolean = false,
    limit: Long = size,
  ): Long = field(at, 8, limit).let { (view, offset) -> view.u64(offset, little) }

  suspend fun block(
    start: Long,
    count: Long,
  ): ByteView {
    if (count < 0 || count > MAX_WALK_BLOCK) malformed()
    val view = load(start, count.toInt())
    val offset = (start - cachedAt).toInt()
    if (offset == 0) return ByteView(view.bytes, count.toInt())
    return ByteView(view.bytes.copyOfRange(offset, offset + count.toInt()), count.toInt())
  }

  private suspend fun field(
    at: Long,
    count: Int,
    limit: Long,
  ): Pair<ByteView, Int> {
    if (at < 0 || at > minOf(limit, size) - count) malformed()
    val view = load(at, count)
    return view to (at - cachedAt).toInt()
  }

  private suspend fun load(
    start: Long,
    count: Int,
  ): ByteView {
    if (start >= cachedAt && start + count <= cachedAt + cachedLength) return ByteView(cached, cachedLength)
    if (start < 0 || count < 0 || count > size - start) malformed()
    val wanted = minOf(maxOf(count, WALK_READ_AHEAD).toLong(), size - start).toInt()
    if (reads >= MAX_WALK_READS || bytesRead + wanted > MAX_WALK_BYTES) malformed()
    currentCoroutineContext().ensureActive()
    reads++
    bytesRead += wanted
    val bytes = picture.read(start, wanted)
    if (bytes.size < count) malformed()
    cached = bytes
    cachedAt = start
    cachedLength = minOf(bytes.size, wanted)
    return ByteView(cached, cachedLength)
  }
}

internal suspend fun <T> walkPicture(
  picture: PictureBytes,
  walk: suspend PictureWalk.() -> T,
): T? =
  try {
    PictureWalk(picture).walk()
  } catch (_: MalformedPicture) {
    null
  }

internal fun <T> completeInPlace(block: suspend () -> T): T {
  var outcome: Result<T>? = null
  block.startCoroutine(Continuation(EmptyCoroutineContext) { outcome = it })
  return checkNotNull(outcome) { "A walk over bytes in memory suspended." }.getOrThrow()
}

internal const val MAX_WALK_READS: Int = 1 shl 16

internal const val MAX_WALK_BYTES: Long = 16L shl 20

internal const val MAX_WALK_BLOCK: Int = 4 shl 20

internal const val WALK_READ_AHEAD: Int = 64

@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.webcodecs.internal.interop.ArrayBuffer
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.Uint8Array
import dev.jordond.filmstrip.webcodecs.internal.interop.await
import dev.jordond.filmstrip.webcodecs.internal.interop.fetch
import dev.jordond.filmstrip.webcodecs.internal.interop.toByteArray
import kotlin.js.ExperimentalWasmJsInterop

internal fun interface HeaderBytes {
  suspend fun read(
    start: Long,
    count: Int,
  ): ByteArray
}

internal fun headerBytesOf(bytes: ByteArray): HeaderBytes = HeaderBytes { start, count -> bytes.rangeOf(start, count) }

internal fun headerBytesOf(buffer: ArrayBuffer): HeaderBytes {
  val view = Uint8Array(buffer)
  return HeaderBytes { start, count ->
    val from = start.coerceIn(0L, view.length.toLong()).toInt()
    view.subarray(from, minOf(view.length.toLong(), from + count.toLong()).toInt()).toByteArray()
  }
}

internal fun headerBytesOf(url: String): HeaderBytes = RangedUrl { start, count -> fetchRange(url, start, count) }

internal class RangeAnswer(
  val bytes: ByteArray,
  val isWhole: Boolean,
)

internal class RangedUrl(
  private val fetch: suspend (start: Long, count: Int) -> RangeAnswer,
) : HeaderBytes {
  private val blocks = mutableMapOf<Long, ByteArray>()
  private var whole: ByteArray? = null

  override suspend fun read(
    start: Long,
    count: Int,
  ): ByteArray {
    whole?.let { return it.rangeOf(start, count) }
    if (count > RANGE_BLOCK) return ranged(start, count) ?: read(start, count)
    val out = ByteArray(count)
    var filled = 0
    while (filled < count) {
      val at = start + filled
      val index = at / RANGE_BLOCK
      val block = blocks[index] ?: ranged(index * RANGE_BLOCK, RANGE_BLOCK)?.also { keep(index, it) }
      block ?: return read(start, count)
      val offset = (at - index * RANGE_BLOCK).toInt()
      val taken = minOf(block.size - offset, count - filled)
      if (taken > 0) {
        block.copyInto(out, filled, offset, offset + taken)
        filled += taken
        continue
      }
      val rest = ranged(at, count - filled) ?: return read(start, count)
      if (rest.isEmpty()) break
      rest.copyInto(out, filled)
      filled += rest.size
    }
    return if (filled == count) out else out.copyOf(filled)
  }

  private fun keep(
    index: Long,
    block: ByteArray,
  ) {
    if (blocks.size >= MAX_RANGE_BLOCKS) blocks.remove(blocks.keys.first())
    blocks[index] = block
  }

  private suspend fun ranged(
    start: Long,
    count: Int,
  ): ByteArray? {
    val answer = fetch(start, count)
    if (!answer.isWhole) return answer.bytes
    whole = answer.bytes
    blocks.clear()
    return null
  }
}

internal const val RANGE_BLOCK: Int = 64 shl 10

internal const val MAX_RANGE_BLOCKS: Int = 16

internal suspend fun fetchRange(
  url: String,
  start: Long,
  count: Int,
): RangeAnswer {
  val range = JsOptions().put("Range", "bytes=$start-${start + count - 1}").build()
  val response = fetch(url, JsOptions().put("headers", range).build()).await()
  if (response.status == HTTP_RANGE_NOT_SATISFIABLE) return RangeAnswer(ByteArray(0), isWhole = false)
  val whole = response.status == HTTP_OK
  check(whole || response.status == HTTP_PARTIAL) { "The server answered ${response.status} for a range of $url." }
  return RangeAnswer(Uint8Array(response.arrayBuffer().await()).toByteArray(), whole)
}

private fun ByteArray.rangeOf(
  start: Long,
  count: Int,
): ByteArray {
  val from = start.coerceIn(0L, size.toLong()).toInt()
  return copyOfRange(from, minOf(size.toLong(), from + count.toLong()).toInt())
}

private const val HTTP_OK = 200
private const val HTTP_PARTIAL = 206
private const val HTTP_RANGE_NOT_SATISFIABLE = 416

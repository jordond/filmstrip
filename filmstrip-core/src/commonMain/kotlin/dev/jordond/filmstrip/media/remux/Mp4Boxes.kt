package dev.jordond.filmstrip.media.remux

import kotlinx.io.Buffer
import kotlinx.io.readByteArray

internal fun Buffer.box(
  type: String,
  body: Buffer.() -> Unit,
) {
  val inner = Buffer().apply(body)
  if (inner.size + 8 > Int.MAX_VALUE) malformedRemux("a box of ${inner.size} bytes")
  writeInt((inner.size + 8).toInt())
  write(type.encodeToByteArray())
  write(inner, inner.size)
}

internal fun Buffer.fullBox(
  type: String,
  version: Int,
  flags: Int,
  body: Buffer.() -> Unit,
) = box(type) {
  writeInt((version shl 24) or flags)
  body()
}

internal fun Buffer.zeros(count: Int) {
  repeat(count) { writeByte(0) }
}

internal fun boxOf(
  type: String,
  body: Buffer.() -> Unit,
): ByteArray {
  val out = Buffer()
  out.box(type, body)
  return out.readByteArray()
}

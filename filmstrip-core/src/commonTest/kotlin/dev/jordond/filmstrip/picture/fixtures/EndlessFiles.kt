package dev.jordond.filmstrip.picture.fixtures

import dev.jordond.filmstrip.picture.bytes.ascii

internal fun repeating(
  opening: ByteArray,
  step: ByteArray,
): (Long, Int) -> ByteArray {
  val period = ByteArray(step.size * ((MIN_PERIOD + step.size - 1) / step.size)) { step[it % step.size] }
  return { start, count ->
    val bytes = ByteArray(count)
    var filled = 0
    if (start < opening.size) {
      filled = minOf(count.toLong(), opening.size - start).toInt()
      opening.copyInto(bytes, 0, start.toInt(), start.toInt() + filled)
    }
    if (filled < count) {
      var at = ((start + filled - opening.size) % period.size).toInt()
      while (filled < count) {
        val chunk = minOf(count - filled, period.size - at)
        period.copyInto(bytes, filled, at, at + chunk)
        filled += chunk
        at = 0
      }
    }
    bytes
  }
}

internal fun bigTiffHeader(count: Long): ByteArray =
  bytes {
    ascii("II").u16(43, little = true).u16(8, little = true).u16(0, little = true)
    u64(16, little = true)
    u64(count, little = true)
  }

private const val MIN_PERIOD = 4096

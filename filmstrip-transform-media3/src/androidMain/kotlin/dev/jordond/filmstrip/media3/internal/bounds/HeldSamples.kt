package dev.jordond.filmstrip.media3.internal.bounds

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import java.io.EOFException

@UnstableApi
internal class HeldSamples(
  private val limit: Int = HELD_SAMPLE_BYTES,
) {
  private var bytes = ByteArray(0)
  private var size = 0

  fun clear() {
    size = 0
  }

  fun read(
    input: DataReader,
    length: Int,
    allowEndOfInput: Boolean,
  ): Int {
    val chunk = minOf(length, CHUNK_BYTES)
    makeRoom(chunk)
    val read = input.read(bytes, size, chunk)
    if (read == C.RESULT_END_OF_INPUT) {
      if (allowEndOfInput) return read
      throw EOFException()
    }
    size += read
    return read
  }

  fun read(
    data: ParsableByteArray,
    length: Int,
  ) {
    makeRoom(length)
    data.readBytes(bytes, size, length)
    size += length
  }

  fun take(
    sampleSize: Int,
    offset: Int,
  ): ByteArray {
    val end = size - offset
    if (sampleSize < 0 || offset < 0 || sampleSize > end) {
      throw ParserException.createForMalformedContainer("a sample of $sampleSize bytes ends past the $size read", null)
    }
    val sample = bytes.copyOfRange(end - sampleSize, end)
    bytes.copyInto(bytes, 0, end, size)
    size = offset
    return sample
  }

  private fun makeRoom(length: Int) {
    val needed = size.toLong() + length
    if (needed > limit) {
      throw ParserException.createForMalformedContainer("a sample runs past the $limit bytes one may take", null)
    }
    if (needed > bytes.size) bytes = bytes.copyOf(maxOf(needed, minOf(limit.toLong(), bytes.size * 2L)).toInt())
  }
}

internal const val HELD_SAMPLE_BYTES = 64 * 1024 * 1024

private const val CHUNK_BYTES = 64 * 1024

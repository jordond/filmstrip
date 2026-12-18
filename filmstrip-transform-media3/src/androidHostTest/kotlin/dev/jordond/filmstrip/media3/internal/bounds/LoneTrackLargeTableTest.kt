package dev.jordond.filmstrip.media3.internal.bounds

import androidx.media3.common.util.UnstableApi
import io.kotest.matchers.shouldBe
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertFailsWith

@UnstableApi
class LoneTrackLargeTableTest : LoneTrackCase() {
  @Test
  fun `a hidden table too large for the plain extractor to load fails the way it fails`() {
    val (bytes, zeros) = withLargeChunkOffsets(mp4Of(audio(), video(), moovLast = true))

    val plain = assertFailsWith<IllegalStateException> { Run(bytes, null, zeros = zeros) }
    assertFailsWith<IllegalStateException> { Run(bytes, LoneTrack.Audio, zeros = zeros) }.message shouldBe plain.message
  }

  private fun withLargeChunkOffsets(file: ByteArray): Pair<ByteArray, Long> {
    val buffer = ByteBuffer.wrap(file)
    val chain = mutableListOf<Int>()
    var at = lastChild(buffer, 0, file.size)
    repeat(CHAIN_DEPTH) {
      chain += at
      at = lastChild(buffer, at + HEADER_BYTES, at + buffer.getInt(at))
    }
    val offsets = at
    val grown = LARGE_TABLE_BYTES - buffer.getInt(offsets)
    chain.forEach { buffer.putInt(it, (buffer.getInt(it).toLong() + grown).toInt()) }
    buffer.putInt(offsets, LARGE_TABLE_BYTES.toInt())
    buffer.put(offsets + Int.SIZE_BYTES, "co64".encodeToByteArray())
    val head = file.copyOf(offsets + HEADER_BYTES + TABLE_HEAD_BYTES)
    return head to (file.size.toLong() + grown - head.size)
  }

  private fun lastChild(
    buffer: ByteBuffer,
    from: Int,
    to: Int,
  ): Int {
    var at = from
    while (at + buffer.getInt(at) < to) at += buffer.getInt(at)
    return at
  }

  private companion object {
    const val CHAIN_DEPTH = 5
    const val HEADER_BYTES = 8
    const val TABLE_HEAD_BYTES = 8
    const val LARGE_TABLE_BYTES = 2_300_000_000L
  }
}

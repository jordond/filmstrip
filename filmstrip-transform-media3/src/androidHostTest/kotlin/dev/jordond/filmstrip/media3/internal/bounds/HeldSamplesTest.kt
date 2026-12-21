package dev.jordond.filmstrip.media3.internal.bounds

import androidx.media3.common.DataReader
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.test.assertFailsWith

@UnstableApi
class HeldSamplesTest {
  @Test
  fun `a claimed length asks for no more than a chunk at a time`() {
    var asked = 0
    val reader =
      DataReader { _, _, length ->
        asked = length
        1
      }

    HeldSamples().read(reader, Int.MAX_VALUE, false) shouldBe 1
    asked shouldBeLessThan HELD_SAMPLE_BYTES
  }

  @Test
  fun `a sample past the limit is refused`() {
    val held = HeldSamples(limit = 8)
    held.read(ParsableByteArray(ByteArray(8)), 8)

    assertFailsWith<ParserException> { held.read(ParsableByteArray(ByteArray(1)), 1) }
  }

  @Test
  fun `a sample that claims more than was read is refused`() {
    val held = HeldSamples()
    held.read(ParsableByteArray(byteArrayOf(1, 2, 3)), 3)

    assertFailsWith<ParserException> { held.take(4, 0) }
    assertFailsWith<ParserException> { held.take(2, 2) }
    held.take(2, 1).toList() shouldBe listOf<Byte>(1, 2)
    held.take(1, 0).toList() shouldBe listOf<Byte>(3)
  }
}

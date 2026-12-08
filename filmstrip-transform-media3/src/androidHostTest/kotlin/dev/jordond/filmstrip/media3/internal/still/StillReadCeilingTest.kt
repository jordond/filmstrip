package dev.jordond.filmstrip.media3.internal.still

import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test
import kotlin.test.assertFailsWith

class StillReadCeilingTest {
  @Test
  fun theCeilingIsAnEighthOfTheHeapAndNeverMoreThanThePeakCeiling() {
    val heap = 512L * 1024 * 1024

    stillEncodedCeiling(heap) shouldBe heap / ENCODED_HEAP_DIVISOR
    stillEncodedCeiling(Long.MAX_VALUE) shouldBe PICTURE_PEAK_CEILING
    stillEncodedCeiling() shouldBeLessThanOrEqual Runtime.getRuntime().maxMemory() / ENCODED_HEAP_DIVISOR
  }

  @Test
  fun aDeclaredLengthPastTheCeilingIsRefusedBeforeAnythingIsRead() {
    val refused =
      assertFailsWith<StillDecodeFailure> {
        readStillBytes(declared = 101, ceiling = 100) { error("nothing may be read") }
      }

    refused.message shouldBe stillTooLargeToRead(100)
  }

  @Test
  fun aStreamPastTheCeilingIsRefusedByNameWhateverItDeclares() {
    val chunks = ArrayDeque(List(3) { ByteArray(40) })

    val refused =
      assertFailsWith<StillDecodeFailure> {
        readStillBytes(
          declared = null,
          ceiling = 100,
        ) { chunks.removeFirstOrNull() }
      }

    refused.message shouldContain "100 bytes"
    refused.message shouldNotContain "content://"
  }

  @Test
  fun aStreamAtTheCeilingIsRead() {
    val chunks = ArrayDeque(listOf(ByteArray(60), ByteArray(40)))

    readStillBytes(declared = null, ceiling = 100) { chunks.removeFirstOrNull() }.size shouldBe 100
  }

  @Test
  fun anOutOfMemoryWhileReadingIsTheSameRefusal() {
    val refused =
      assertFailsWith<StillDecodeFailure> {
        readStillBytes(declared = null, ceiling = 100) { throw OutOfMemoryError("Java heap space") }
      }

    refused.message shouldBe stillTooLargeToRead(100)
  }
}

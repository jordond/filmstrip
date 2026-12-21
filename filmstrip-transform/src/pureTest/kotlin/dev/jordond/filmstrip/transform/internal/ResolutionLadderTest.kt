package dev.jordond.filmstrip.transform.internal

import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class ResolutionLadderTest {
  @Test
  fun `the ladder descends so the first rung that opens is the largest that works`() {
    val pixels = RESOLUTION_LADDER.map { it.width.toLong() * it.height }

    pixels shouldBe pixels.sortedDescending()
    withClue("a repeated rung would be probed twice") { (pixels.distinct().size == pixels.size).shouldBeTrue() }
  }

  @Test
  fun `every rung is even on both axes since an encoder rejects an odd dimension`() {
    RESOLUTION_LADDER.forEach { size ->
      withClue("$size is odd") { (size.width % 2 == 0 && size.height % 2 == 0).shouldBeTrue() }
    }
  }

  @Test
  fun `the HDR probe runs at the cheapest rung`() {
    HDR_PROBE_SIZE shouldBe RESOLUTION_LADDER.last()
  }
}

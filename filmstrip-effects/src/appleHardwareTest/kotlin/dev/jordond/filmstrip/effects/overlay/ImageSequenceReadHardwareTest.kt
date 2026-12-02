package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effects.assertRasterReads
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class ImageSequenceReadHardwareTest {
  @Test
  fun `the raster reads a heics the same way every time`() {
    assertRasterReads()
    val misses = orderMisses(orderedReads(listOf(HEICS, JPEG)))

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  private companion object {
    const val HEICS = "public.heics"
    const val JPEG = "public.jpeg"
  }
}

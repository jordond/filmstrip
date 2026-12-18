package dev.jordond.filmstrip.media3.internal.bounds

import io.kotest.matchers.shouldBe
import kotlin.test.Test

class Media3ClipReadsTest {
  @Test
  fun `reads that left a window out say so`() {
    Media3ClipReads(emptyMap(), missedWindows = 1).readsEveryWindow shouldBe false
  }

  @Test
  fun `reads with no window left out read every one`() {
    Media3ClipReads.None.readsEveryWindow shouldBe true
    Media3ClipReads(emptyMap(), emptyMap(), emptyMap()).readsEveryWindow shouldBe true
  }
}

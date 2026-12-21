package dev.jordond.filmstrip.internal

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class DisplayPixelAspectTest {
  @Test
  fun `a display wider than the picture implies wide pixels`() {
    pixelAspectOfDisplay(480, 360, 640, 360) shouldBe 4f / 3f
    pixelAspectOfDisplay(720, 480, 640, 480) shouldBe 640f * 480 / (480 * 720)
  }

  @Test
  fun `a display the shape of the picture implies square pixels`() {
    pixelAspectOfDisplay(640, 360, 640, 360).shouldBeNull()
    pixelAspectOfDisplay(1280, 720, 1281, 720).shouldBeNull()
    pixelAspectOfDisplay(640, 360, 1280, 720).shouldBeNull()
  }

  @Test
  fun `a size that is missing or empty implies nothing`() {
    pixelAspectOfDisplay(0, 360, 640, 360).shouldBeNull()
    pixelAspectOfDisplay(640, 360, 640, 0).shouldBeNull()
  }
}

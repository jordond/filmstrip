package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.geometry.Size
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class RouteWriterBufferTest {
  @Test
  fun `a buffer handed at another size than the frame is left to the route writer`() {
    refusedByRouteWriter(SurfaceChange.Handed, HALVED, FRAME, writerPinsBuffer = true) shouldBe true
  }

  @Test
  fun `a buffer handed at the frame size is the one the route takes`() {
    refusedByRouteWriter(SurfaceChange.Handed, FRAME, FRAME, writerPinsBuffer = true) shouldBe false
  }

  @Test
  fun `a buffer handed at another size is taken where nothing pins it`() {
    refusedByRouteWriter(SurfaceChange.Handed, HALVED, FRAME, writerPinsBuffer = false) shouldBe false
  }

  @Test
  fun `a lost surface is never left to the route writer`() {
    refusedByRouteWriter(SurfaceChange.Lost, null, FRAME, writerPinsBuffer = true) shouldBe false
  }

  private companion object {
    val FRAME = Size(640, 360)
    val HALVED = Size(320, 180)
  }
}

package dev.jordond.filmstrip.player

import android.view.Surface
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.geometry.Size
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test

class AttachPreviewSurfaceTest {
  private val surface = mockk<Surface>(relaxed = true)

  @Test
  fun `a view target engine is handed the surface and size and its handle comes back`() {
    val handle = Cancellable { }
    val engine = mockk<PlayerEngine>(relaxed = true, moreInterfaces = arrayOf(Media3ViewTarget::class))
    every { (engine as Media3ViewTarget).attachSurface(surface, FRAME) } returns handle

    playerOn(engine).attachPreviewSurface(surface, FRAME) shouldBe handle

    verify(exactly = 1) { (engine as Media3ViewTarget).attachSurface(surface, FRAME) }
  }

  @Test
  fun `an engine with no view to draw into leaves the surface alone`() {
    val engine = mockk<PlayerEngine>(relaxed = true)

    playerOn(engine).attachPreviewSurface(surface, FRAME).cancel()
    playerOn(null).attachPreviewSurface(surface, FRAME).cancel()
  }

  @Test
  fun `a size with a side that is not positive is refused before the engine hears of it`() {
    val engine = mockk<PlayerEngine>(relaxed = true, moreInterfaces = arrayOf(Media3ViewTarget::class))

    listOf(Size(0, 360), Size(640, 0), Size(-1, 360), Size(640, -1)).forEach { size ->
      shouldThrow<IllegalArgumentException> { playerOn(engine).attachPreviewSurface(surface, size) }
    }

    verify(exactly = 0) { (engine as Media3ViewTarget).attachSurface(any(), any()) }
  }

  @Test
  fun `a size past 8K UHD in pixels is refused before the engine hears of it`() {
    val engine = mockk<PlayerEngine>(relaxed = true, moreInterfaces = arrayOf(Media3ViewTarget::class))

    listOf(Size(7681, 4320), Size(Int.MAX_VALUE, Int.MAX_VALUE), Size(16_384, 16_384)).forEach { size ->
      shouldThrow<IllegalArgumentException> { playerOn(engine).attachPreviewSurface(surface, size) }
    }
    playerOn(engine).attachPreviewSurface(surface, Size(7680, 4320))

    verify(exactly = 1) { (engine as Media3ViewTarget).attachSurface(any(), any()) }
  }

  private fun playerOn(engine: PlayerEngine?): VideoPlayer =
    mockk<VideoPlayer>(relaxed = true).also { every { it.engine() } returns engine }

  private companion object {
    val FRAME = Size(640, 360)
  }
}

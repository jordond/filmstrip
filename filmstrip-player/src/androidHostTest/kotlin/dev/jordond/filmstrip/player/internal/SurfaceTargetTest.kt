package dev.jordond.filmstrip.player.internal

import android.graphics.Bitmap
import android.view.Surface
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media3.internal.route.PreviewTargetKind
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test

class SurfaceTargetTest {
  private val surface = mockk<Surface>(relaxed = true).also { every { it.isValid } returns true }
  private val target = SurfaceTarget(surface, FRAME)

  @Test
  fun `each attachment is its own key and the target shows SDR only`() {
    (target.key === target).shouldBeTrue()
    (target.key === SurfaceTarget(surface, FRAME).key).shouldBeFalse()
    target.kind shouldBe PreviewTargetKind.Surface
    target.showsSdrOnly.shouldBeTrue()
    target.routeHolder().shouldBeNull()
  }

  @Test
  fun `applying hands the output the surface at its size`() {
    val output = mockk<PreviewOutput>(relaxed = true)

    target.applyTo(output)

    verify(exactly = 1) { output.set(surface, FRAME) }
    verify(exactly = 0) { output.clear(any()) }
  }

  @Test
  fun `clearing takes the surface from the output`() {
    val output = mockk<PreviewOutput>(relaxed = true)

    target.clearFrom(output)

    verify(exactly = 1) { output.clear(surface) }
    verify(exactly = 0) { output.set(any(), any()) }
  }

  @Test
  fun `releasing takes the surface from the output and leaves it alone`() {
    val output = mockk<PreviewOutput>(relaxed = true)

    target.release(output)
    target.release(null)

    verify(exactly = 1) { output.clear(surface) }
    verify(exactly = 0) { surface.release() }
  }

  @Test
  fun `the same surface attached again is not cleared from the output`() {
    val output = mockk<PreviewOutput>(relaxed = true)

    target.replacedBy(SurfaceTarget(surface, PORTRAIT), output)

    verify(exactly = 0) { output.clear(any()) }
  }

  @Test
  fun `another surface replacing it is cleared from the output`() {
    val output = mockk<PreviewOutput>(relaxed = true)

    target.replacedBy(SurfaceTarget(mockk<Surface>(relaxed = true), FRAME), output)

    verify(exactly = 1) { output.clear(surface) }
  }

  @Test
  fun `capturing an invalid surface reports no frame`() {
    every { surface.isValid } returns false
    var called = false
    var frame: Bitmap? = null

    target.capture {
      called = true
      frame = it
    }

    called.shouldBeTrue()
    frame.shouldBeNull()
  }

  private companion object {
    val FRAME = Size(640, 360)
    val PORTRAIT = Size(360, 640)
  }
}

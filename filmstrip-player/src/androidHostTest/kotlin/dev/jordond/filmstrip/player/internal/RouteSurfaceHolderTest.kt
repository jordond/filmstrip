package dev.jordond.filmstrip.player.internal

import android.graphics.PixelFormat
import android.os.Handler
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import dev.jordond.filmstrip.geometry.Size
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test

class RouteSurfaceHolderTest {
  private val real = mockk<SurfaceHolder>(relaxed = true)
  private val registered = mutableListOf<SurfaceHolder.Callback>()
  private val view =
    mockk<SurfaceView>().also {
      every { it.holder } returns real
      every { real.addCallback(any()) } answers { registered += firstArg<SurfaceHolder.Callback>() }
      every { real.removeCallback(any()) } answers { registered -= firstArg<SurfaceHolder.Callback>() }
    }
  private val pending = mutableListOf<Runnable>()
  private val queued =
    mockk<Handler>().also {
      every { it.post(any()) } answers {
        pending += firstArg<Runnable>()
        true
      }
    }
  private val surface = mockk<Surface>(relaxed = true)
  private val output = RouteOutput()
  private val events = Events()

  @Test
  fun `a surface view holder forwards every callback with itself as the holder`() {
    val holder = SurfaceViewRouteHolder(view, queued)
    holder.addCallback(events)

    registered.single().surfaceCreated(real)
    registered.single().surfaceChanged(real, PixelFormat.RGBA_8888, FRAME.width, FRAME.height)
    registered.single().surfaceDestroyed(real)

    events.seen shouldContainExactly
      listOf("created", "changed ${PixelFormat.RGBA_8888} ${FRAME.width}x${FRAME.height}", "destroyed")
    events.holders.forEach { it shouldBeSameInstanceAs holder }
  }

  @Test
  fun `a surface view holder keeps forwarding through a destroy and a recreate`() {
    val holder = SurfaceViewRouteHolder(view, queued)
    holder.addCallback(events)
    val forward = registered.single()

    forward.surfaceDestroyed(real)
    forward.surfaceCreated(real)
    forward.surfaceChanged(real, PixelFormat.RGBA_8888, FRAME.width, FRAME.height)

    events.seen shouldContainExactly
      listOf("destroyed", "created", "changed ${PixelFormat.RGBA_8888} ${FRAME.width}x${FRAME.height}")
    events.holders.forEach { it shouldBeSameInstanceAs holder }
  }

  @Test
  fun `a surface view holder registers a callback once and removes the one it registered`() {
    val holder = SurfaceViewRouteHolder(view, queued)
    holder.addCallback(events)
    holder.addCallback(events)
    registered.size shouldBe 1

    holder.removeCallback(events)

    registered.shouldBeEmpty()
  }

  @Test
  fun `a surface view holder sizes and formats the view on the main thread`() {
    val holder = SurfaceViewRouteHolder(view, queued)

    holder.setFixedSize(FRAME.width, FRAME.height)
    holder.setFormat(PixelFormat.RGBA_8888)
    verify(exactly = 0) { real.setFixedSize(any(), any()) }
    verify(exactly = 0) { real.setFormat(any()) }

    pending.forEach(Runnable::run)

    verify { real.setFixedSize(FRAME.width, FRAME.height) }
    verify { real.setFormat(PixelFormat.RGBA_8888) }
  }

  @Test
  fun `a surface view holder hands out the view's surface`() {
    every { real.surface } returns surface
    val holder = SurfaceViewRouteHolder(view, queued)

    holder.surface shouldBeSameInstanceAs surface
  }

  @Test
  fun `a surface view holder hands out another output each time the route writer drops the one it wrote to`() {
    val holder = SurfaceViewRouteHolder(view, queued, output)
    val outputs = mutableListOf(output.replacements)

    holder.addCallback(events)
    outputs += output.replacements
    registered.single().surfaceDestroyed(real)
    outputs += output.replacements
    holder.setFixedSize(1, 1)
    registered.single().surfaceChanged(real, PixelFormat.RGBA_8888, FRAME.width, FRAME.height)
    outputs += output.replacements
    holder.removeCallback(events)
    outputs += output.replacements

    outputs.distinct() shouldContainExactly outputs
  }

  @Test
  fun `a surface view holder keeps its output through a change the route writer asked nothing of`() {
    val holder = SurfaceViewRouteHolder(view, queued, output)
    holder.addCallback(events)
    val standing = output.replacements

    registered.single().surfaceChanged(real, PixelFormat.RGBA_8888, FRAME.width, FRAME.height)

    output.replacements shouldBe standing
  }

  @Test
  fun `a surface view holder keeps its output while the route writer asks for another size`() {
    val holder = SurfaceViewRouteHolder(view, queued, output)
    holder.addCallback(Resizing(holder))
    val standing = output.replacements

    registered.single().surfaceChanged(real, PixelFormat.RGBA_8888, CONSUMER.width, CONSUMER.height)
    output.replacements shouldBe standing
    registered.single().surfaceChanged(real, PixelFormat.RGBA_8888, FRAME.width, FRAME.height)

    (output.replacements == standing) shouldBe false
  }

  @Test
  fun `a surface view holder counts the change after the route writer asks for the size it already has`() {
    val holder = SurfaceViewRouteHolder(view, queued, output)
    holder.addCallback(events)
    registered.single().surfaceChanged(real, PixelFormat.RGBA_8888, FRAME.width, FRAME.height)
    val standing = output.replacements

    holder.setFixedSize(FRAME.width, FRAME.height)
    output.replacements shouldBe standing
    registered.single().surfaceChanged(real, PixelFormat.RGBA_8888, FRAME.width, FRAME.height)

    output.replacements shouldBe standing + 1
  }

  @Test
  fun `a surface view holder counts a destroyed surface only once the route writer has let go of it`() {
    val holder = SurfaceViewRouteHolder(view, queued, output)
    val seen = mutableListOf<Int>()
    holder.addCallback(
      object : SurfaceHolder.Callback by events {
        override fun surfaceDestroyed(holder: SurfaceHolder) {
          seen += output.replacements
        }
      },
    )
    val standing = output.replacements

    registered.single().surfaceDestroyed(real)

    seen shouldContainExactly listOf(standing)
    output.replacements shouldBe standing + 1
  }

  @Test
  fun `a second surface view counts as another output only once the route writer takes it`() {
    SurfaceViewRouteHolder(view, queued, output).addCallback(events)
    val standing = output.replacements

    val next = SurfaceViewRouteHolder(view, queued, output)
    output.replacements shouldBe standing
    next.addCallback(Resizing(next))

    output.replacements shouldBe standing + 1
  }

  private fun Size.text(): String = "${width}x$height"

  private fun inline(): Handler =
    mockk<Handler>().also {
      every { it.post(any()) } answers {
        firstArg<Runnable>().run()
        true
      }
    }

  private class Resizing(
    private val asked: SurfaceHolder,
  ) : SurfaceHolder.Callback {
    override fun surfaceCreated(holder: SurfaceHolder): Unit = Unit

    override fun surfaceChanged(
      holder: SurfaceHolder,
      format: Int,
      width: Int,
      height: Int,
    ) {
      if (width != FRAME.width) asked.setFixedSize(FRAME.width, FRAME.height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder): Unit = Unit
  }

  private class Events : SurfaceHolder.Callback {
    val seen = mutableListOf<String>()
    val holders = mutableListOf<SurfaceHolder>()

    override fun surfaceCreated(holder: SurfaceHolder) {
      holders += holder
      seen += "created"
    }

    override fun surfaceChanged(
      holder: SurfaceHolder,
      format: Int,
      width: Int,
      height: Int,
    ) {
      holders += holder
      seen += "changed $format ${width}x$height"
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
      holders += holder
      seen += "destroyed"
    }
  }

  private companion object {
    val FRAME = Size(640, 360)
    val CONSUMER = Size(1280, 720)
  }
}

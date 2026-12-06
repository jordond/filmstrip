package dev.jordond.filmstrip.player.internal

import android.graphics.PixelFormat
import android.os.Handler
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media3.internal.route.PreviewTargetKind
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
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
  fun `a surface view holder is the surface view kind and hands out the view's surface`() {
    every { real.surface } returns surface
    val holder = SurfaceViewRouteHolder(view, queued)

    holder.kind shouldBe PreviewTargetKind.SurfaceView
    holder.surface shouldBeSameInstanceAs surface
  }

  @Test
  fun `a bare surface holder stays quiet until it holds a surface`() {
    val holder = BareSurfaceRouteHolder(inline())
    holder.addCallback(events)

    holder.setFixedSize(FRAME.width, FRAME.height)
    holder.setFormat(PixelFormat.RGBA_8888)

    events.seen.shouldBeEmpty()
    holder.surface.shouldBeNull()
    holder.size.text() shouldBe FRAME.text()
  }

  @Test
  fun `a bare surface holder reports a created surface at the consumer size`() {
    val holder = BareSurfaceRouteHolder(inline())
    holder.addCallback(events)

    holder.create(surface, CONSUMER)

    events.seen shouldContainExactly
      listOf("created", "changed ${PixelFormat.UNKNOWN} ${CONSUMER.width}x${CONSUMER.height}")
    events.holders.forEach { it shouldBeSameInstanceAs holder }
    holder.surface shouldBeSameInstanceAs surface
  }

  @Test
  fun `a bare surface holder reports a fixed size and format as a change`() {
    val holder = BareSurfaceRouteHolder(inline())
    holder.create(surface, CONSUMER)
    holder.addCallback(events)

    holder.setFixedSize(FRAME.width, FRAME.height)
    holder.setFormat(PixelFormat.RGBA_8888)

    events.seen shouldContainExactly
      listOf(
        "changed ${PixelFormat.UNKNOWN} ${FRAME.width}x${FRAME.height}",
        "changed ${PixelFormat.RGBA_8888} ${FRAME.width}x${FRAME.height}",
      )
    holder.size.text() shouldBe FRAME.text()
  }

  @Test
  fun `a bare surface holder goes back to the consumer size when sized from layout`() {
    val holder = BareSurfaceRouteHolder(inline())
    holder.create(surface, CONSUMER)
    holder.setFixedSize(FRAME.width, FRAME.height)
    holder.addCallback(events)

    holder.setSizeFromLayout()

    events.seen shouldContainExactly listOf("changed ${PixelFormat.UNKNOWN} ${CONSUMER.width}x${CONSUMER.height}")
    holder.size.text() shouldBe CONSUMER.text()
  }

  @Test
  fun `a bare surface holder delivers the size and format standing when its callbacks run`() {
    val holder = BareSurfaceRouteHolder(queued)
    holder.create(surface, CONSUMER)
    pending.clear()
    holder.addCallback(events)

    holder.setFixedSize(1, 1)
    holder.setFixedSize(FRAME.width, FRAME.height)
    holder.setFormat(PixelFormat.RGBA_8888)
    events.seen.shouldBeEmpty()
    pending.forEach(Runnable::run)

    events.seen shouldContainExactly List(3) { "changed ${PixelFormat.RGBA_8888} ${FRAME.width}x${FRAME.height}" }
  }

  @Test
  fun `a bare surface holder keeps its fixed size and format through a destroy and a recreate`() {
    val holder = BareSurfaceRouteHolder(inline())
    holder.create(surface, CONSUMER)
    holder.setFixedSize(FRAME.width, FRAME.height)
    holder.setFormat(PixelFormat.RGBA_8888)
    holder.addCallback(events)
    val next = mockk<Surface>(relaxed = true)

    holder.destroy()
    holder.setFixedSize(FRAME.width, FRAME.height)
    holder.surface.shouldBeNull()
    holder.create(next, CONSUMER)

    events.seen shouldContainExactly
      listOf("destroyed", "created", "changed ${PixelFormat.RGBA_8888} ${FRAME.width}x${FRAME.height}")
    events.holders.forEach { it shouldBeSameInstanceAs holder }
    holder.surface shouldBeSameInstanceAs next
  }

  @Test
  fun `a bare surface holder reports a destroy once`() {
    val holder = BareSurfaceRouteHolder(inline())
    holder.create(surface, CONSUMER)
    holder.addCallback(events)

    holder.destroy()
    holder.destroy()

    events.seen shouldContainExactly listOf("destroyed")
  }

  @Test
  fun `a bare surface holder registers a callback once and stops calling it once removed`() {
    val holder = BareSurfaceRouteHolder(inline())
    holder.addCallback(events)
    holder.addCallback(events)
    holder.create(surface, CONSUMER)
    events.seen.size shouldBe 2

    holder.removeCallback(events)
    holder.setFixedSize(FRAME.width, FRAME.height)
    holder.destroy()

    events.seen.size shouldBe 2
    holder.kind shouldBe PreviewTargetKind.BareSurface
  }

  private fun Size.text(): String = "${width}x$height"

  private fun inline(): Handler =
    mockk<Handler>().also {
      every { it.post(any()) } answers {
        firstArg<Runnable>().run()
        true
      }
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

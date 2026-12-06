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

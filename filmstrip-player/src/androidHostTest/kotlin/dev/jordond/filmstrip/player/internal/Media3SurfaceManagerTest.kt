package dev.jordond.filmstrip.player.internal

import android.os.Handler
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import dev.jordond.filmstrip.geometry.Size
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Media3SurfaceManagerTest {
  private val holder = mockk<SurfaceHolder>(relaxed = true)
  private val resizes = slot<SurfaceHolder.Callback>()
  private val view =
    mockk<SurfaceView>().also {
      every { it.holder } returns holder
      every { holder.addCallback(capture(resizes)) } returns Unit
    }
  private val target = SurfaceViewTarget(view)

  @Test
  fun `attaching takes the view up and fixes its buffer to the rendered frame`() =
    runTest {
      val rig = Rig(this, rendered = FRAME)

      rig.manager.attach(target)
      runCurrent()

      rig.manager.attached shouldBe target
      rig.manager.previewTarget shouldBe target
      rig.manager.applications shouldBe 1
      verify(exactly = 1) { holder.setFixedSize(FRAME.width, FRAME.height) }
    }

  @Test
  fun `a view attached before anything is rendered keeps the buffer it has`() =
    runTest {
      val rig = Rig(this, rendered = null)

      rig.manager.attach(target)
      runCurrent()

      verify(exactly = 0) { holder.setFixedSize(any(), any()) }
    }

  @Test
  fun `the buffer only moves when the rendered frame does`() =
    runTest {
      val rig = Rig(this, rendered = null)

      rig.manager.fixBuffer(target, FRAME)
      rig.manager.fixBuffer(target, FRAME)
      rig.manager.fixBuffer(target, PORTRAIT)
      rig.manager.fixBuffer(null, FRAME)

      verify(exactly = 1) { holder.setFixedSize(FRAME.width, FRAME.height) }
      verify(exactly = 1) { holder.setFixedSize(PORTRAIT.width, PORTRAIT.height) }
    }

  @Test
  fun `detaching lets the view go and says so on the engine's dispatcher`() =
    runTest {
      val rig = Rig(this, rendered = FRAME)
      rig.manager.attach(target)
      runCurrent()

      rig.manager.detach(view)
      rig.detaches shouldBe 0
      runCurrent()

      rig.detaches shouldBe 1
      rig.manager.attached shouldBe null
      rig.manager.previewTarget shouldBe null
      verify(exactly = 1) { holder.removeCallback(resizes.captured) }
    }

  @Test
  fun `detaching a view the player is not drawing into changes nothing`() =
    runTest {
      val rig = Rig(this, rendered = FRAME)
      val other = mockk<SurfaceView>().also { every { it.holder } returns mockk(relaxed = true) }
      rig.manager.attach(target)
      runCurrent()

      rig.manager.detach(other)
      runCurrent()

      rig.detaches shouldBe 0
      rig.manager.attached shouldBe target
      rig.manager.previewTarget shouldBe target
    }

  @Test
  fun `a raw surface is detached by identity`() =
    runTest {
      val rig = Rig(this, rendered = FRAME)
      val surface = mockk<Surface>(relaxed = true)
      val raw = SurfaceTarget(surface, FRAME)
      rig.manager.attach(raw)
      runCurrent()

      rig.manager.detach(mockk<Surface>(relaxed = true))
      runCurrent()
      rig.manager.attached shouldBe raw

      rig.manager.detach(raw)
      runCurrent()
      rig.manager.attached shouldBe null
      rig.manager.previewTarget shouldBe null
      rig.detaches shouldBe 1
    }

  @Test
  fun `a raw surface attached again replaces its earlier attachment`() =
    runTest {
      val rig = Rig(this, rendered = FRAME)
      val surface = mockk<Surface>(relaxed = true)
      val first = SurfaceTarget(surface, FRAME)
      val second = SurfaceTarget(surface, PORTRAIT)
      rig.manager.attach(first)
      runCurrent()

      rig.manager.attach(second)
      runCurrent()

      rig.manager.attached shouldBe second
      rig.manager.previewTarget shouldBe second
      rig.manager.applications shouldBe 2
    }

  @Test
  fun `detaching a raw surface twice does nothing the second time`() =
    runTest {
      val rig = Rig(this, rendered = FRAME)
      val surface = mockk<Surface>(relaxed = true)
      val raw = SurfaceTarget(surface, FRAME)
      rig.manager.attach(raw)
      runCurrent()

      rig.manager.detach(raw)
      runCurrent()
      rig.manager.detach(raw)
      runCurrent()

      rig.detaches shouldBe 1
    }

  @Test
  fun `the handle of a replaced attachment of the same surface detaches nothing`() =
    runTest {
      val rig = Rig(this, rendered = FRAME)
      val surface = mockk<Surface>(relaxed = true)
      val first = SurfaceTarget(surface, FRAME)
      val second = SurfaceTarget(surface, PORTRAIT)
      rig.manager.attach(first)
      rig.manager.attach(second)
      runCurrent()

      rig.manager.detach(first)
      runCurrent()

      rig.manager.attached shouldBe second
      rig.manager.previewTarget shouldBe second
      rig.detaches shouldBe 0
    }

  @Test
  fun `a detach reports it cleared once the player thread ran it, also when nothing matched`() =
    runTest {
      val rig = Rig(this, rendered = FRAME)
      val raw = SurfaceTarget(mockk<Surface>(relaxed = true), FRAME)
      rig.manager.attach(raw)
      runCurrent()
      var cleared = 0

      rig.manager.detach(raw) { cleared++ }
      rig.manager.detach(raw) { cleared++ }
      runCurrent()

      cleared shouldBe 2
    }

  @Test
  fun `a view taken up again has its buffer fixed again`() =
    runTest {
      val rig = Rig(this, rendered = FRAME)
      rig.manager.attach(target)
      runCurrent()
      rig.manager.detach(view)
      runCurrent()

      rig.manager.attach(target)
      runCurrent()

      verify(exactly = 2) { holder.setFixedSize(FRAME.width, FRAME.height) }
    }

  @Test
  fun `a resize with no player standing touches nothing`() =
    runTest {
      val rig = Rig(this, rendered = FRAME, graphUp = true)
      rig.manager.attach(target)
      runCurrent()

      resizes.captured.surfaceChanged(holder, 0, PORTRAIT.width, PORTRAIT.height)

      rig.manager.applications shouldBe 1
      rig.manager.redraws shouldBe 0
      rig.manager.represents shouldBe 0
      rig.represents shouldBe 0
    }

  @Test
  fun `releasing forgets the view the player drew into`() =
    runTest {
      val rig = Rig(this, rendered = FRAME)
      rig.manager.attach(target)
      runCurrent()

      rig.manager.release()

      rig.manager.attached shouldBe null
    }

  @Test
  fun `a detach the handler refuses still reports it cleared`() =
    runTest {
      val rig = Rig(this, rendered = FRAME, posts = false)
      var cleared = 0

      rig.manager.detach(SurfaceTarget(mockk<Surface>(relaxed = true), FRAME)) { cleared++ }

      cleared shouldBe 1
    }

  @Test
  fun `a detach reports cleared as soon as the surface is cleared, before the slot is represented`() =
    runTest {
      val player = mockk<PreviewOutput>(relaxed = true)
      val rig = Rig(this, rendered = FRAME, graphUp = true, player = player)
      val raw = SurfaceTarget(mockk<Surface>(relaxed = true), FRAME)
      rig.manager.attach(raw)
      runCurrent()
      var representsAtClear = -1

      rig.manager.detach(raw) { representsAtClear = rig.represents }
      runCurrent()

      representsAtClear shouldBe 0
    }

  @Test
  fun `a surface replaced by another is cleared before the next is set at the size it was given`() =
    runTest {
      val player = mockk<PreviewOutput>(relaxed = true)
      val rig = Rig(this, rendered = FRAME, player = player)
      val firstSurface = mockk<Surface>(relaxed = true)
      val secondSurface = mockk<Surface>(relaxed = true)
      rig.manager.attach(SurfaceTarget(firstSurface, FRAME))
      runCurrent()

      rig.manager.attach(SurfaceTarget(secondSurface, SMALL))
      runCurrent()

      verifyOrder {
        player.set(firstSurface, FRAME)
        player.clear(firstSurface)
        player.set(secondSurface, SMALL)
      }
    }

  @Test
  fun `the same surface attached again is not cleared on its way to the new size`() =
    runTest {
      val player = mockk<PreviewOutput>(relaxed = true)
      val rig = Rig(this, rendered = FRAME, player = player)
      val surface = mockk<Surface>(relaxed = true)
      rig.manager.attach(SurfaceTarget(surface, FRAME))
      runCurrent()

      rig.manager.attach(SurfaceTarget(surface, SMALL))
      runCurrent()

      verify(exactly = 0) { player.clear(surface) }
      verify(exactly = 1) { player.set(surface, SMALL) }
    }

  @Test
  fun `a surface handed back after a drawn one was detached under a paused graph is seeked back`() =
    runTest {
      val player = mockk<PreviewOutput>(relaxed = true)
      val rig = Rig(this, rendered = FRAME, graphUp = true, player = player, drawn = true)
      val surface = mockk<Surface>(relaxed = true)
      val first = SurfaceTarget(surface, FRAME)
      rig.manager.attach(first)
      runCurrent()
      rig.manager.detach(first)
      runCurrent()
      val lost = rig.lostRepresents

      rig.manager.attach(SurfaceTarget(surface, FRAME))
      runCurrent()

      rig.handedRepresents shouldBe 1
      rig.lostRepresents shouldBe lost
    }

  @Test
  fun `a surface handed back after one detached before anything was drawn is not seeked back`() =
    runTest {
      val player = mockk<PreviewOutput>(relaxed = true)
      val rig = Rig(this, rendered = FRAME, graphUp = true, player = player, drawn = false)
      val surface = mockk<Surface>(relaxed = true)
      val first = SurfaceTarget(surface, FRAME)
      rig.manager.attach(first)
      runCurrent()
      rig.manager.detach(first)
      runCurrent()

      rig.manager.attach(SurfaceTarget(surface, FRAME))
      runCurrent()

      rig.handedRepresents shouldBe 0
    }

  @Test
  fun `only the first surface after a detach is seeked back for it`() =
    runTest {
      val player = mockk<PreviewOutput>(relaxed = true)
      val rig = Rig(this, rendered = FRAME, graphUp = true, player = player, drawn = true)
      val surface = mockk<Surface>(relaxed = true)
      val first = SurfaceTarget(surface, FRAME)
      rig.manager.attach(first)
      runCurrent()
      rig.manager.detach(first)
      runCurrent()
      rig.manager.attach(SurfaceTarget(surface, FRAME))
      runCurrent()
      rig.drawn = false

      rig.manager.attach(SurfaceTarget(surface, SMALL))
      runCurrent()

      rig.handedRepresents shouldBe 1
    }

  @Test
  fun `releasing the manager clears the surface off the player`() =
    runTest {
      val player = mockk<PreviewOutput>(relaxed = true)
      val rig = Rig(this, rendered = FRAME, player = player)
      val surface = mockk<Surface>(relaxed = true)
      rig.manager.attach(SurfaceTarget(surface, FRAME))
      runCurrent()

      rig.manager.release()

      verify(exactly = 1) { player.clear(surface) }
    }

  private inner class Rig(
    scope: TestScope,
    rendered: Size?,
    graphUp: Boolean = false,
    player: PreviewOutput? = null,
    posts: Boolean = true,
    var drawn: Boolean = false,
  ) {
    var detaches = 0
    var represents = 0
    var lostRepresents = 0
    var handedRepresents = 0
    var represent: (Boolean) -> Unit = { lost ->
      represents++
      if (lost) lostRepresents++ else handedRepresents++
    }

    private val handler =
      mockk<Handler>().also {
        every { it.post(any()) } answers {
          if (posts) firstArg<Runnable>().run()
          posts
        }
      }

    val manager =
      Media3SurfaceManager(
        scope = scope,
        handler = handler,
        player = { player },
        rendered = { rendered },
        graphUp = { graphUp },
        onDetached = { detaches++ },
        drawnOnto = { drawn },
        represent = { lost -> represent(lost) },
      )
  }

  private companion object {
    val FRAME = Size(1920, 1080)
    val PORTRAIT = Size(1080, 1920)
    val SMALL = Size(320, 180)
  }
}

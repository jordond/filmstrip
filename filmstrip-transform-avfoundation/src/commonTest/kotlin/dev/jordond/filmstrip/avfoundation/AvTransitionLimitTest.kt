package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.avfoundation.internal.export.AvDriver
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionShape
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class AvTransitionLimitTest {
  private val driver =
    AvDriver(
      prober = MediaProber { error("no probe") },
      components = ComponentRegistry.Builder().build(),
      lightMixLimit = { LIGHT_MIX },
    )

  private val edged =
    TransitionEdge.entries.flatMap { edge ->
      listOf(TransitionKind.Wipe(edge), TransitionKind.Slide(edge), TransitionKind.Push(edge))
    }

  private fun ask(
    kind: TransitionKind,
    shape: TransitionShape,
    drawsPicture: Boolean = true,
    hdr: Boolean = false,
  ) = TransitionAsk(kind, shape, drawsPicture, overlapsSound = true, hdr = hdr)

  @Test
  fun `a wipe a slide and a push are drawn on every shape and grade`() {
    edged.forEach { kind ->
      TransitionShape.entries.forEach { shape ->
        driver.transitionLimit(ask(kind, shape)).shouldBeNull()
        driver.transitionLimit(ask(kind, shape, hdr = true)).shouldBeNull()
        driver.transitionLimit(ask(kind, shape, drawsPicture = false)).shouldBeNull()
      }
    }
  }

  @Test
  fun `a dissolve keeps the light mix limit on a kept hdr grade only`() {
    driver.transitionLimit(ask(TransitionKind.Dissolve, TransitionShape.BetweenVideos, hdr = true)) shouldBe LIGHT_MIX
    driver.transitionLimit(ask(TransitionKind.Dissolve, TransitionShape.BetweenVideos)).shouldBeNull()
  }

  private companion object {
    const val LIGHT_MIX = "this device cannot mix in light"
  }
}

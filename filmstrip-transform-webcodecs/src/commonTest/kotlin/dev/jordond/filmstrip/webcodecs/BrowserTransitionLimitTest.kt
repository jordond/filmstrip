package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionShape
import dev.jordond.filmstrip.webcodecs.internal.browserTransitionLimit
import io.kotest.matchers.nulls.shouldBeNull
import kotlin.test.Test

class BrowserTransitionLimitTest {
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
  fun aWipeASlideAndAPushAreDrawnOnEveryShapeAndGrade() {
    edged.forEach { kind ->
      TransitionShape.entries.forEach { shape ->
        browserTransitionLimit(ask(kind, shape)).shouldBeNull()
        browserTransitionLimit(ask(kind, shape, hdr = true)).shouldBeNull()
        browserTransitionLimit(ask(kind, shape, drawsPicture = false)).shouldBeNull()
      }
    }
  }

  @Test
  fun aDissolveAndAFadeThroughAreNotRefused() {
    TransitionShape.entries.forEach { shape ->
      browserTransitionLimit(ask(TransitionKind.Dissolve, shape)).shouldBeNull()
      browserTransitionLimit(ask(TransitionKind.FadeThrough(), shape)).shouldBeNull()
    }
  }
}

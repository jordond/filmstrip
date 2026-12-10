package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.test.everyTransitionKind
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionShape
import dev.jordond.filmstrip.webcodecs.internal.browserTransitionLimit
import dev.jordond.filmstrip.webcodecs.internal.render.edgeGeometryOf
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import kotlin.test.Test

class EveryTransitionKindTest {
  @Test
  fun everyKindHasNoLimitOnAnySdrShape() {
    for (kind in everyTransitionKind) {
      for (shape in TransitionShape.entries) {
        val ask = TransitionAsk(kind, shape, drawsPicture = true, overlapsSound = true, hdrTransfer = null)

        withClue("$kind $shape") { shouldNotThrowAny { browserTransitionLimit(ask) }.shouldBeNull() }
      }
    }
  }

  @Test
  fun everyKindHasAnEdgeMotion() {
    for (kind in everyTransitionKind) {
      withClue("$kind") { shouldNotThrowAny { edgeGeometryOf(kind, progress = 0.5, width = 320, height = 180) } }
      withClue("$kind on a layer") {
        shouldNotThrowAny { edgeGeometryOf(kind, progress = 0.5, width = 120, height = 80, originX = 40, originY = 50) }
      }
    }
  }
}

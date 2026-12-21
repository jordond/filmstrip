package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalFilmstripApi::class)
class BrowserWipePreviewMediaTest : BrowserWipeCase() {
  @Test
  fun eachKindPlayedThroughItsWindowPreviewsTheExportsFrameAtAMiddleSlot() =
    runTest(timeout = TIMEOUT) {
      listOf(
        TransitionKind.Wipe(TransitionEdge.End),
        TransitionKind.Slide(TransitionEdge.Top),
        TransitionKind.Push(TransitionEdge.Bottom),
      ).forEach { kind ->
        withRun(pair(kind)) { run ->
          val edge = run.edgeOf(1)
          val middle = edge.slots.first + (edge.slots.last - edge.slots.first) / 2
          listOf(edge.slots.first + 1, middle).forEach { slot ->
            assertDrawn(edge, slot, run.sourceOf(0, slot), run.sourceOf(1, slot), run, "played", true)
          }
        }
      }
    }

  @Test
  fun aSeekIntoAPushWindowAndBackPreviewsTheExportsFrames() =
    runTest(timeout = TIMEOUT) {
      withRun(pair(TransitionKind.Push(TransitionEdge.Start))) { run ->
        val edge = run.edgeOf(1)
        listOf(edge.slots.last - 1, edge.slots.first + 1).forEach { slot ->
          assertDrawn(edge, slot, run.sourceOf(0, slot), run.sourceOf(1, slot), run, "sought", true)
        }
      }
    }

  private companion object {
    val TIMEOUT = 5.minutes
  }
}

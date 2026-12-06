@file:OptIn(ExperimentalFilmstripApi::class)

package dev.jordond.filmstrip.sample.ui.screen

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class TransitionPickTest {
  @Test
  fun `a first pick of an edged kind starts from the start edge`() {
    val picked = null.switchedTo(TransitionPick.Slide, ROOM)

    picked?.kind shouldBe TransitionKind.Slide(TransitionEdge.Start)
    picked?.duration shouldBe 1.seconds
  }

  @Test
  fun `switching between the edged kinds keeps the edge and the length`() {
    val wipe = Transition(TransitionKind.Wipe(TransitionEdge.Bottom), 2.seconds)

    val slide = wipe.switchedTo(TransitionPick.Slide, ROOM)
    val push = slide.switchedTo(TransitionPick.Push, ROOM)

    slide?.kind shouldBe TransitionKind.Slide(TransitionEdge.Bottom)
    push?.kind shouldBe TransitionKind.Push(TransitionEdge.Bottom)
    push?.duration shouldBe 2.seconds
  }

  @Test
  fun `a kind with no edge drops it and the next edged kind starts over`() {
    val wipe = Transition(TransitionKind.Wipe(TransitionEdge.Top), 1.seconds)

    val dissolve = wipe.switchedTo(TransitionPick.Dissolve, ROOM)

    dissolve?.kind shouldBe TransitionKind.Dissolve
    dissolve.switchedTo(TransitionPick.Push, ROOM)?.kind shouldBe TransitionKind.Push(TransitionEdge.Start)
  }

  @Test
  fun `none clears the transition`() {
    Transition(TransitionKind.Push(TransitionEdge.End), 1.seconds).switchedTo(TransitionPick.None, ROOM).shouldBeNull()
  }

  @Test
  fun `the length is clamped to the room the kind has`() {
    val wipe = Transition(TransitionKind.Wipe(TransitionEdge.End), 4.seconds)

    wipe.switchedTo(TransitionPick.Push, 3.seconds)?.duration shouldBe 3.seconds
  }

  private companion object {
    val ROOM = 5.seconds
  }
}

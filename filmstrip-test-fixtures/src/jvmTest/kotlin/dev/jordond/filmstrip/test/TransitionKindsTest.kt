package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class TransitionKindsTest {
  @Test
  fun everyKindHasAnEntry() {
    val declared =
      TransitionKind::class.java.declaredClasses
        .filter { TransitionKind::class.java.isAssignableFrom(it) }
        .toSet()

    everyTransitionKind.map { it.javaClass }.toSet() shouldBe declared
  }

  @Test
  fun everyEdgeHasADirectionalEntry() {
    everyTransitionKind.filterIsInstance<TransitionKind.Wipe>().map { it.from } shouldContainExactlyInAnyOrder
      TransitionEdge.entries
    everyTransitionKind.filterIsInstance<TransitionKind.Slide>().map { it.from } shouldContainExactlyInAnyOrder
      TransitionEdge.entries
    everyTransitionKind.filterIsInstance<TransitionKind.Push>().map { it.from } shouldContainExactlyInAnyOrder
      TransitionEdge.entries
  }
}

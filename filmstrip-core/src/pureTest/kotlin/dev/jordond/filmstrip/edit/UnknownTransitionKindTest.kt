package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.InternalFilmstripApi
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

@OptIn(InternalFilmstripApi::class)
class UnknownTransitionKindTest {
  private data object Unknown : TransitionKind()

  @Test
  fun aKindWithNoOverlapBranchThrows() {
    assertFailsWith<IllegalStateException> { Transition(Unknown, 1.seconds).overlap }.message shouldBe
      "No overlap for transition kind Unknown."
  }

  @Test
  fun aKindWithNoLeadBranchThrows() {
    assertFailsWith<IllegalStateException> { transitionLeadOf(Transition(Unknown, 1.seconds)) }.message shouldBe
      "No lead for transition kind Unknown."
  }
}

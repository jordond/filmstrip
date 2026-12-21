package dev.jordond.filmstrip

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test

class FailureDetailFramesTest {
  @Test
  fun `a throwable with no message names where it was thrown`() {
    val detail = thrownFrom(depth = 3) { IllegalArgumentException() }.failureDetail()

    detail.lineSequence().first() shouldBe "java.lang.IllegalArgumentException"
    detail shouldContain "descend"
  }

  @Test
  fun `each throwable keeps only its first frames`() {
    val detail = thrownFrom(depth = 40) { IllegalStateException("deep") }.failureDetail()

    detail.lines().filter { it.trimStart().startsWith("at ") } shouldHaveSize FAILURE_FRAMES
  }

  @Test
  fun `a cause keeps its own frames and drops the elided ones`() {
    val cause = thrownFrom(depth = 2) { IllegalArgumentException("inner") }
    val detail = IllegalStateException("outer", cause).failureDetail()
    val causeLines = detail.lines().dropWhile { !it.startsWith("Caused by: ") }

    causeLines.first() shouldBe "Caused by: java.lang.IllegalArgumentException: inner"
    causeLines.drop(1).first() shouldContain "at "
    detail shouldNotContain "... "
  }

  private fun thrownFrom(
    depth: Int,
    make: () -> Throwable,
  ): Throwable =
    try {
      descend(depth, make)
    } catch (thrown: Throwable) {
      thrown
    }

  private fun descend(
    depth: Int,
    make: () -> Throwable,
  ): Nothing = if (depth == 0) throw make() else descend(depth - 1, make)
}

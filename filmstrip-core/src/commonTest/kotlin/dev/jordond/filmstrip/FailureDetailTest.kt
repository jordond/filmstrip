package dev.jordond.filmstrip

import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.test.Test

class FailureDetailTest {
  @Test
  fun `a throwable with no message names its class`() {
    IllegalArgumentException().failureDetail().lineSequence().first() shouldContain "IllegalArgumentException"
  }

  @Test
  fun `a cause under the throwable is named after it`() {
    val detail = IllegalStateException("outer", IllegalArgumentException("inner")).failureDetail()

    detail shouldContain "outer"
    detail shouldContain "inner"
  }

  @Test
  fun `a message over several lines is kept whole`() {
    val thrown = IllegalStateException("first\nat second\n...third")

    thrown.failureDetail().startsWith(thrown.toString()) shouldBe true
  }

  @Test
  fun `no throwable keeps more than its cap of frames`() {
    val detail = deep(40).failureDetail()

    detail.lines().drop(1).size shouldBeLessThanOrEqual FAILURE_FRAMES
  }

  private fun deep(depth: Int): Throwable =
    try {
      descend(depth)
    } catch (thrown: IllegalStateException) {
      thrown
    }

  private fun descend(depth: Int): Nothing = if (depth == 0) throw IllegalStateException("deep") else descend(depth - 1)
}

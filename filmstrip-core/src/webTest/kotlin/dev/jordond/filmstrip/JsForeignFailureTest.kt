package dev.jordond.filmstrip

import io.kotest.matchers.shouldBe
import kotlin.test.Test

internal expect fun throwJsTypeError()

class JsForeignFailureTest {
  private fun caught(block: () -> Unit): Throwable =
    try {
      block()
      error("nothing was thrown")
    } catch (thrown: Throwable) {
      thrown
    }

  @Test
  fun aJavaScriptErrorIsForeign() {
    caught { throwJsTypeError() }.isJsForeignFailure() shouldBe true
  }

  @Test
  fun aKotlinExceptionIsNotForeign() {
    IllegalStateException("ours").isJsForeignFailure() shouldBe false
    IndexOutOfBoundsException().isJsForeignFailure() shouldBe false
  }

  @Test
  fun aKotlinErrorIsNotForeign() {
    NotImplementedError().isJsForeignFailure() shouldBe false
  }
}

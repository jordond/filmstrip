package dev.jordond.filmstrip.diagnostics

import dev.jordond.filmstrip.InternalFilmstripApi
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.test.Test

@OptIn(InternalFilmstripApi::class)
class RootFramesTest {
  @Test
  fun framesComeFromTheDeepestCauseAsClassMethodAndLine() {
    val root =
      NoSuchElementException().apply {
        stackTrace =
          arrayOf(
            StackTraceElement("tx6", "a", "SourceFile", 42),
            StackTraceElement("androidx.media3.effect.Lane", "composite", "Lane.kt", 46),
          )
      }
    val top = RuntimeException("Error processing video frames", root)

    rootFramesOf(top) shouldBe listOf("tx6.a:42", "androidx.media3.effect.Lane.composite:46")
  }

  @Test
  fun aFrameWithNoLineKeepsItsClassAndMethod() {
    val root =
      IllegalStateException().apply {
        stackTrace =
          arrayOf(
            StackTraceElement("a.B", "unknown", null, -1),
            StackTraceElement("a.B", "native", null, -2),
          )
      }

    rootFramesOf(root) shouldBe listOf("a.B.unknown", "a.B.native")
  }

  @Test
  fun atMostFiveFramesAreRead() {
    val root =
      IllegalStateException().apply {
        stackTrace = Array(12) { StackTraceElement("a.B", "m$it", "B.kt", it + 1) }
      }

    rootFramesOf(root) shouldBe (0 until 5).map { "a.B.m$it:${it + 1}" }
  }

  @Test
  fun aPathInAFrameIsRedacted() {
    val root =
      IllegalStateException().apply {
        stackTrace = arrayOf(StackTraceElement("a.B", "m", "/data/user/0/app/files/B.kt", 3))
      }

    rootFramesOf(root) shouldBe listOf("a.B.m:3")
  }

  @Test
  fun aThrowableWithNoFramesReadsNone() {
    val root = IllegalStateException("stripped").apply { stackTrace = emptyArray() }

    rootFramesOf(RuntimeException(root)).shouldBeEmpty()
  }
}

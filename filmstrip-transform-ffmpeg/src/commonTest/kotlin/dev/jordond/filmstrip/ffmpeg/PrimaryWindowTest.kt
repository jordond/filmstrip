package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.lowering.PrimaryWindow
import dev.jordond.filmstrip.ffmpeg.internal.lowering.primaryWindowOf
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class PrimaryWindowTest {
  private val window =
    PrimaryWindow(slot = 45L, firsts = listOf(0L, 30L, 60L), ends = listOf(36L, 66L, 90L), FrameRate.of(30))

  @Test
  fun `drops a clip that ends at or before the window`() {
    window.dropped(0) shouldBe true
    window.dropped(1) shouldBe false
    window.dropped(2) shouldBe false
  }

  @Test
  fun `windows only the kept clips that start at or before the window`() {
    window.windowedIndices shouldBe listOf(1)
  }

  @Test
  fun `counts the slots a windowed clip skips from where it starts`() {
    window.skipped(1) shouldBe 15L
    window.skipped(2) shouldBe 0L
    window.skipped(0) shouldBe 0L
  }

  @Test
  fun `a window no clip covers is no window`() {
    primaryWindowOf(slot = 30L, firsts = listOf(0L, 31L), ends = listOf(30L, 60L), FrameRate.of(30)) shouldBe null
  }

  @Test
  fun `a window one kept clip covers is a window`() {
    primaryWindowOf(slot = 30L, firsts = listOf(0L, 30L), ends = listOf(30L, 60L), FrameRate.of(30))
      ?.windowedIndices shouldBe listOf(1)
  }
}

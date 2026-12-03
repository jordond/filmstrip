package dev.jordond.filmstrip.compose

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.VideoPlayer
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class RememberVideoSurfaceStateTest {
  @Test
  fun `a null player holds an empty covered state, and a player passed later is followed by a fresh one`() =
    runTest {
      val engine = RecordingEngine()
      val player = filmstripWith(engine).preview(testComposition("surface.mp4"))
      var current: VideoPlayer? by mutableStateOf(null)
      val states = mutableListOf<VideoSurfaceState>()

      val runtime = ComposeRuntime(this)
      runtime.setContent { states += rememberVideoSurfaceState(current) }
      val empty = states.last()
      empty.outputSize shouldBe Size(0, 0)
      empty.coverSurface shouldBe true

      current = player
      runtime.settle()
      engine.reportPreviewInfo(previewInfo(WIDE))
      runtime.settle()

      states.last() shouldNotBeSameInstanceAs empty
      states.last().outputSize shouldBe WIDE
      empty.outputSize shouldBe Size(0, 0)

      runtime.dispose()
      player.close()
    }

  private companion object {
    val WIDE = Size(1920, 1080)
  }
}

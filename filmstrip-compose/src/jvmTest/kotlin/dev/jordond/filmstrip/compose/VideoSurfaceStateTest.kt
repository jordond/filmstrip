package dev.jordond.filmstrip.compose

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class VideoSurfaceStateTest {
  @Test
  fun `the first size is taken at once, since nothing is on screen to protect`() {
    val state = VideoSurfaceState()

    state.onOutputSize(WIDE)

    state.outputSize shouldBe WIDE
  }

  @Test
  fun `a size reported for a composition that is still loading waits for its first frame`() {
    val state = presenting(WIDE)

    state.onStatus(PlaybackStatus.Preparing)
    state.onOutputSize(TALL)

    state.outputSize shouldBe WIDE
    state.coverSurface shouldBe true
  }

  @Test
  fun `the size and the cover move together, so the box and the picture change on one frame`() {
    val state = presenting(WIDE)
    state.onStatus(PlaybackStatus.Preparing)
    state.onOutputSize(TALL)

    state.onEvent(PlaybackEvent.FirstFrameRendered)

    state.outputSize shouldBe TALL
    state.coverSurface shouldBe false
  }

  @Test
  fun `a size that arrives with the surface uncovered is taken at once`() {
    val state = presenting(WIDE)

    state.onOutputSize(TALL)

    state.outputSize shouldBe TALL
  }

  @Test
  fun `a load that failed stops covering rather than waiting on a frame that is not coming`() {
    val state = presenting(WIDE)
    state.onStatus(PlaybackStatus.Preparing)
    state.onOutputSize(TALL)

    state.onStatus(PlaybackStatus.Error(PlaybackError.SourceUnreadable("nothing to read")))

    state.coverSurface shouldBe false
    state.outputSize shouldBe TALL
  }

  @Test
  fun `a second swap replaces the size the first one was waiting to show`() {
    val state = presenting(WIDE)
    state.onStatus(PlaybackStatus.Preparing)
    state.onOutputSize(TALL)
    state.onOutputSize(SQUARE)

    state.onEvent(PlaybackEvent.FirstFrameRendered)

    state.outputSize shouldBe SQUARE
  }

  private fun presenting(size: Size): VideoSurfaceState =
    VideoSurfaceState().apply {
      onOutputSize(size)
      onEvent(PlaybackEvent.FirstFrameRendered)
    }

  private companion object {
    val WIDE = Size(1920, 1080)
    val TALL = Size(1080, 1920)
    val SQUARE = Size(1080, 1080)
  }
}

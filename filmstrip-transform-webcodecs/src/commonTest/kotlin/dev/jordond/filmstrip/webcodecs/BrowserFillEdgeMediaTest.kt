package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.geometry.placementOf
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class BrowserFillEdgeMediaTest {
  @Test
  fun barsLandWhereTheSharedTestPutsThem() =
    runTest {
      listOf(Size(384, 218), Size(384, 220)).forEach { second ->
        val composition =
          Composition(
            tracks =
              listOf(
                Track(
                  listOf(
                    Clip(MediaSource.ofBytes(makeClip(OUTPUT.width, OUTPUT.height, frames = FRAMES) { _, _ -> GREY })),
                    Clip(MediaSource.ofBytes(makeClip(second.width, second.height, frames = FRAMES) { _, _ -> GREY })),
                  ),
                ),
              ),
            audio = AudioSpec.Remove,
            fill = Fill.Blurred(),
          )

        renderOf(composition).clips.last().hasBars shouldBe placementOf(second, emptyList(), OUTPUT).leavesBars
      }
    }

  @Test
  fun aCanvasThatFillsTheFrameHasNoCoverToDraw() =
    runTest {
      val square = MediaSource.ofBytes(makeClip(36, 36, frames = FRAMES) { _, _ -> GREY })
      val wide = Crop(AspectRatio(16, 9), Fit.Contain)
      val pan = KenBurns(NormalizedRect.Full, NormalizedRect(0f, 0f, 0.5f, 0.5f))
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(square, effects = listOf(wide, pan))))),
          audio = AudioSpec.Remove,
          fill = Fill.Blurred(),
        )

      val clip = renderOf(composition).clips.single()

      clip.canvases.size shouldBe 1
      clip.hasBars shouldBe false
    }

  private companion object {
    val OUTPUT = Size(64, 36)
    val GREY = Rgb(128, 128, 128)
    const val FRAMES = 2
  }
}

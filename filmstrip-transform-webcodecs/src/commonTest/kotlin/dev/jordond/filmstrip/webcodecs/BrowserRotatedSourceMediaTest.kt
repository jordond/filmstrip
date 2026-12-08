package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.picture.PictureOrientation
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class BrowserRotatedSourceMediaTest {
  @Test
  fun aRotatedClipExportsUpright() =
    runTest {
      for (rotation in listOf(90, 180, 270)) {
        val orientation = PictureOrientation.of(rotation, false)
        val shown = orientation.orientedSize(STORED)
        val composition =
          Composition(
            tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(quadrantClip(rotation)))))),
            audio = AudioSpec.Remove,
          )

        val frame = decodeFrames(outputOf(exportOf(composition, MediaSink.Uri("")))).last()

        withClue("rotation $rotation") {
          Size(frame.width, frame.height) shouldBe shown
          for (y in listOf(shown.height / 4, shown.height * 3 / 4)) {
            for (x in listOf(shown.width / 4, shown.width * 3 / 4)) {
              val source = orientation.sourceOf(x, y, shown)
              assertReads(
                quadrantAt(source.x, source.y),
                frame.at((x + HALF) / shown.width, (y + HALF) / shown.height),
                "($x, $y)",
                Rgb.DEFAULT_TOLERANCE.toFloat(),
              )
            }
          }
        }
      }
    }

  private suspend fun quadrantClip(rotation: Int): ByteArray =
    makePixelClip(
      width = STORED.width,
      height = STORED.height,
      frameRate = FrameRate.of(FRAME_RATE),
      rotation = rotation,
    ) { _, x, y -> quadrantAt(x, y) }

  private fun quadrantAt(
    x: Int,
    y: Int,
  ): Rgb {
    val left = x < STORED.width / 2
    val top = y < STORED.height / 2
    return when {
      top && left -> Rgb.Red
      top -> Rgb.Blue
      left -> Rgb.Green
      else -> Rgb.Grey
    }
  }

  private companion object {
    val STORED = Size(128, 64)
    const val FRAME_RATE = 30
    const val HALF = 0.5
  }
}

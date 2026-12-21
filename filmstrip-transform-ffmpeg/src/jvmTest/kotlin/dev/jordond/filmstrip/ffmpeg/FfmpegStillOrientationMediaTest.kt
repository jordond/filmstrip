package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.Probe
import dev.jordond.filmstrip.ffmpeg.support.StillFormat
import dev.jordond.filmstrip.ffmpeg.support.StillPictures
import dev.jordond.filmstrip.ffmpeg.support.assertCodesNear
import dev.jordond.filmstrip.ffmpeg.support.authoredCodes
import dev.jordond.filmstrip.ffmpeg.support.writtenFrames
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.orientedSamples
import dev.jordond.filmstrip.test.OrientedPictures
import io.kotest.assertions.withClue
import kotlinx.coroutines.test.runTest
import kotlin.math.roundToInt
import kotlin.test.Test

class FfmpegStillOrientationMediaTest {
  private val fixture = FfmpegExportFixture()
  private val spec = ExportSpec().withFrameRate(FrameRate.of(RATE))

  @Test
  fun `every orientation of a png and a jpeg is drawn the way core lays it out`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      for (format in StillFormat.entries) {
        for (orientation in PictureOrientation.entries) {
          val still = StillPictures.source(StillPictures.quadrants(format, orientation))

          assertUpright(Composition(listOf(Track(listOf(Clip(still))))), orientation, "$format $orientation")
        }
      }
    }

  @Test
  fun `a still read at its stored size is turned the same way`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      for (orientation in PictureOrientation.entries) {
        val still = StillPictures.source(StillPictures.quadrants(StillFormat.Png, orientation))
        val composition =
          Composition(
            listOf(
              Track(
                listOf(
                  Clip(
                    still,
                    effects =
                      listOf(
                        Crop(
                          AspectRatio(
                            orientation.orientedSize(OrientedPictures.SIZE).width,
                            orientation.orientedSize(OrientedPictures.SIZE).height,
                          ),
                          Fit.Contain,
                        ),
                      ),
                  ),
                ),
              ),
            ),
          )

        assertUpright(composition, orientation, "cropped $orientation")
      }
    }

  private suspend fun assertUpright(
    composition: Composition,
    orientation: PictureOrientation,
    what: String,
  ) {
    val written = fixture.writtenFrames(fixture.plannedRun(composition, spec))
    val shown = orientation.orientedSize(OrientedPictures.SIZE)
    val expected = orientedSamples(orientation, OrientedPictures.samples(), OrientedPictures.SIZE)
    for ((x, y) in StillPictures.quadrantMiddles(shown)) {
      val probe =
        Probe(
          ((x + 0.5) / shown.width * written.size.width).roundToInt(),
          ((y + 0.5) / shown.height * written.size.height).roundToInt(),
        )
      withClue("$what at $x, $y") {
        assertCodesNear(
          written.codesAt(MIDDLE_SLOT, probe),
          authoredCodes(ArgbColor(expected[y * shown.width + x])),
          TOLERANCE,
          what,
        )
      }
    }
  }

  private companion object {
    const val RATE = 25
    const val MIDDLE_SLOT = 10
    const val TOLERANCE = 4
  }
}

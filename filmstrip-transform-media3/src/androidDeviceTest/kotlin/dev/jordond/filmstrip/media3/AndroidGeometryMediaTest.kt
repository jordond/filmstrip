package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class AndroidGeometryMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aCompositionCropTakesTheFrameDownRatherThanLettingItBeLetterboxed() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()

      val contained = probe.written(composition(source, Fit.Contain), ExportSpec())
      val cropped = probe.written(composition(source, Fit.Crop), ExportSpec())

      val bar = contained.rgbAt(CENTRE_X, EDGE_Y)
      withClue("the contained export left no bar to compare against") {
        (distance(bar, MAGENTA) < COLOR_TOLERANCE) shouldBe true
      }

      val edge = cropped.rgbAt(CENTRE_X, EDGE_Y)
      withClue("the cropped export still has a fill bar at $edge") {
        (distance(edge, MAGENTA) > COLOR_TOLERANCE) shouldBe true
      }
    }

  @Test
  fun aCompositionCropWritesTheSquareFrameItPlanned() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()

      val frame = probe.frame(probe.export(composition(source, Fit.Crop), ExportSpec()))

      withClue("the export did not write the frame the plan named") { SQUARE shouldBe Size(frame.width, frame.height) }
    }

  private fun composition(
    source: MediaSource,
    fit: Fit,
  ) = Composition(
    tracks = listOf(Track(listOf(Clip(source)))),
    effects = listOf(Crop(AspectRatio.Square, fit = fit)),
    fill = Fill.Solid(MAGENTA_ARGB),
  )

  private companion object {
    val SQUARE = Size(360, 360)

    const val EDGE_Y = 0.05f
    const val CENTRE_X = 0.5f

    val MAGENTA_ARGB = ArgbColor(0xFFFF00FF)
    val MAGENTA = Triple(255, 0, 255)

    const val COLOR_TOLERANCE = 30
  }
}

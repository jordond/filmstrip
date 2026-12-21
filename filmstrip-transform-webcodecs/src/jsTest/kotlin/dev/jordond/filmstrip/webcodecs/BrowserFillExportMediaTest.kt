package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class BrowserFillExportMediaTest : BrowserExportCase() {
  @Test
  fun letterboxBarsAreBlackAndTheClipIsNotCropped() =
    runTest {
      val filler = makeClip(color = Rgb.Green)
      val wide =
        makeClip(width = 64, height = 32) { _, y ->
          if (y < WIDE_RED_ROWS) Rgb.Red else Rgb.Blue
        }

      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(filler)), Clip(MediaSource.ofBytes(wide))))),
          audio = AudioSpec.Remove,
        )
      val success = exportOf(composition, MediaSink.Uri(""))

      val frames = decodeFrames(outputOf(success))
      withClue("the export decoded ${frames.size} frames") { (frames.size > 1) shouldBe true }
      val letterboxed = frames.last()

      withClue("the top bar was ${letterboxed.at(0.5, 0.12)}, and a letterbox bar is cleared to black") {
        letterboxed.at(x = 0.5, y = 0.12).isNear(Rgb.Black) shouldBe true
      }
      withClue("the bottom bar was ${letterboxed.at(0.5, 0.88)}, and a letterbox bar is cleared to black") {
        letterboxed.at(x = 0.5, y = 0.88).isNear(Rgb.Black) shouldBe true
      }
      withClue("the top of the letterboxed clip was ${letterboxed.at(0.5, 0.3125)}, and the source's top was red") {
        letterboxed.at(x = 0.5, y = 0.3125).isNear(Rgb.Red) shouldBe true
      }
      withClue("the middle of the letterboxed clip was ${letterboxed.at(0.5, 0.6)}, and the source's middle was blue") {
        letterboxed.at(x = 0.5, y = 0.6).isNear(Rgb.Blue) shouldBe true
      }
    }

  @Test
  fun aSolidFillOfANonBlackColorPaintsTheBars() =
    runTest {
      val success = exportOf(letterboxComposition(Fill.Solid(PURPLE_ARGB)), MediaSink.Uri(""))

      val letterboxed = decodeFrames(outputOf(success)).last()
      withClue("the top bar was ${letterboxed.at(0.5, 0.12)}, and the fill was $PURPLE_RGB") {
        letterboxed.at(x = 0.5, y = 0.12).isNear(PURPLE_RGB) shouldBe true
      }
      withClue("the bottom bar was ${letterboxed.at(0.5, 0.88)}, and the fill was $PURPLE_RGB") {
        letterboxed.at(x = 0.5, y = 0.88).isNear(PURPLE_RGB) shouldBe true
      }
    }

  @Test
  fun aCompositionBrightnessLeavesASolidFillsBarsUntouched() =
    runTest {
      val composition = letterboxComposition(Fill.Solid(PURPLE_ARGB), effects = listOf(Brightness(HALF_BRIGHTNESS)))
      val success = exportOf(composition, MediaSink.Uri(""))

      val letterboxed = decodeFrames(outputOf(success)).last()
      withClue("the top bar was ${letterboxed.at(0.5, 0.12)}, and a composition brightness should not reach it") {
        letterboxed.at(x = 0.5, y = 0.12).isNear(PURPLE_RGB) shouldBe true
      }
      val dimmedBlue = Rgb(Rgb.Blue.red / 2, Rgb.Blue.green / 2, Rgb.Blue.blue / 2)
      withClue("the clip's own pixels read ${letterboxed.at(0.5, 0.6)}, and half of ${Rgb.Blue} is $dimmedBlue") {
        letterboxed.at(x = 0.5, y = 0.6).isNear(dimmedBlue) shouldBe true
      }
    }

  @Test
  fun aPrimaryThatStartsLateOpensOnTheFill() = runTest { assertOpensOnTheFill(ON_GRID_START) }

  @Test
  fun aBlurredFillPaintsBarsThatAreNotFlat() =
    runTest {
      val success = exportOf(letterboxComposition(Fill.Blur), MediaSink.Uri(""))

      val letterboxed = decodeFrames(outputOf(success)).last()
      val nearEdge = letterboxed.at(x = 0.5, y = 0.03)
      val nearClip = letterboxed.at(x = 0.5, y = 0.23)
      withClue("the bar read $nearEdge at the edge and $nearClip near the clip, which is too flat for a blur") {
        !nearEdge.isNear(nearClip, tolerance = FLAT_TOLERANCE) shouldBe true
      }
    }

  @Test
  fun aBlurredFillLeavesTheSharpClipAlone() =
    runTest {
      val success = exportOf(letterboxComposition(Fill.Blur), MediaSink.Uri(""))

      val letterboxed = decodeFrames(outputOf(success)).last()
      val centre = letterboxed.at(x = 0.5, y = 0.6)
      withClue("the sharp region read $centre, and the source's middle was blue") {
        centre.isNear(Rgb.Blue) shouldBe true
      }
    }

  @Test
  fun aFullyDimmedBlurredFillIsBlack() =
    runTest {
      val success = exportOf(letterboxComposition(Fill.Blurred(dim = 1f)), MediaSink.Uri(""))

      val letterboxed = decodeFrames(outputOf(success)).last()
      withClue("a fully dimmed bar was ${letterboxed.at(0.5, 0.12)}, and dim = 1f should read black") {
        letterboxed.at(x = 0.5, y = 0.12).isNear(Rgb.Black) shouldBe true
      }
    }

  @Test
  fun aHalfDimmedBlurredFillIsHalfAsBrightAsUndimmed() =
    runTest {
      val undimmed = exportOf(letterboxComposition(Fill.Blurred(dim = 0f)), MediaSink.Uri(""))
      val halfDimmed = exportOf(letterboxComposition(Fill.Blurred(dim = 0.5f)), MediaSink.Uri(""))

      val undimmedBar = decodeFrames(outputOf(undimmed)).last().at(x = 0.5, y = 0.12)
      val halfDimmedBar = decodeFrames(outputOf(halfDimmed)).last().at(x = 0.5, y = 0.12)
      val expected = Rgb(undimmedBar.red / 2, undimmedBar.green / 2, undimmedBar.blue / 2)
      withClue("half dim read $halfDimmedBar, and half of the undimmed $undimmedBar is $expected") {
        halfDimmedBar.isNear(expected, tolerance = HALF_DIM_TOLERANCE) shouldBe true
      }
    }

  private suspend fun letterboxComposition(
    fill: Fill,
    effects: List<EffectSpec> = emptyList(),
  ): Composition {
    val filler = makeClip(color = Rgb.Green)
    val wide = makeClip(width = 64, height = 32) { _, y -> if (y < WIDE_RED_ROWS) Rgb.Red else Rgb.Blue }
    return Composition(
      tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(filler)), Clip(MediaSource.ofBytes(wide))))),
      effects = effects,
      audio = AudioSpec.Remove,
      fill = fill,
    )
  }
}

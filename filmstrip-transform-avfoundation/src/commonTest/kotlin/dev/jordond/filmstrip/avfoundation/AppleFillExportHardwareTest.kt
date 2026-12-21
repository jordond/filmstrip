package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.color.brightness
import dev.jordond.filmstrip.effects.color.contrast
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.geometry.scale
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AppleFillExportHardwareTest : AppleExportCase() {
  @Test
  fun `letterboxes and does not distort when the aspect does not match`() =
    runTest(timeout = TIMEOUT) {
      val portrait = fixture("apple_export_portrait.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.ofPath(portrait)) { trim(0.seconds, 1.seconds) }
          effects { scale(240, Fit.Contain) }
        }

      val output = temporaryPath("letterbox")
      val success = filmstrip.exportOrFail(composition, ExportSpec(), output)

      success.info.video!!.displaySize shouldBe Size(134, 240)

      remove(output)
    }

  @Test
  fun `fills the letterbox bars with a solid color`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")
      val teal = Triple(0x11, 0xC2, 0xAA)

      val composition =
        compositionOf {
          clip(MediaSource.ofPath(landscape)) { trim(0.seconds, 1.seconds) }
          fill(Fill.Solid(ArgbColor(teal.toArgb())))
          effects { crop(AspectRatio.Square, Fit.Contain) }
        }

      val output = temporaryPath("solid-fill")
      filmstrip.exportOrFail(composition, ExportSpec(), output)

      assertClose(samplePixel(output, 0.5f, 0.05f), teal, "top bar")
      assertClose(samplePixel(output, 0.5f, 0.95f), teal, "bottom bar")

      remove(output)
    }

  @Test
  fun `a composition brightness leaves a solid fill's bars untouched`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")
      val teal = Triple(0x11, 0xC2, 0xAA)

      suspend fun exportedWith(
        name: String,
        factor: Float?,
      ): String {
        val composition =
          compositionOf {
            clip(MediaSource.ofPath(landscape)) { trim(0.seconds, 1.seconds) }
            fill(Fill.Solid(ArgbColor(teal.toArgb())))
            effects {
              crop(AspectRatio.Square, Fit.Contain)
              if (factor != null) brightness(factor)
            }
          }
        val output = temporaryPath("solid-fill-brightness-$name")
        filmstrip.exportOrFail(composition, ExportSpec(), output)
        return output
      }

      val plain = exportedWith("plain", null)
      val dimmed = exportedWith("dimmed", 0.5f)

      assertClose(samplePixel(dimmed, 0.5f, 0.05f), teal, "top bar")
      assertClose(samplePixel(dimmed, 0.5f, 0.95f), teal, "bottom bar")

      val fullCentre = luminance(samplePixel(plain, 0.5f, 0.5f))
      val dimCentre = luminance(samplePixel(dimmed, 0.5f, 0.5f))
      val ratio = dimCentre.toFloat() / fullCentre.toFloat()
      withClue("expected the centre near half brightness, got $ratio ($fullCentre -> $dimCentre)") {
        (ratio in 0.35f..0.65f).shouldBeTrue()
      }

      remove(plain)
      remove(dimmed)
    }

  @Test
  fun `a composition contrast leaves a solid fill's bars untouched`() =
    runTest(timeout = TIMEOUT) {
      val teal = Triple(0x11, 0xC2, 0xAA)

      suspend fun exportedWith(
        name: String,
        factor: Float?,
      ): String {
        val composition =
          compositionOf {
            image(ImageSource.ofPath(photoFile()), PHOTO)
            fill(Fill.Solid(ArgbColor(teal.toArgb())))
            effects {
              crop(AspectRatio.Square, Fit.Contain)
              if (factor != null) contrast(factor)
            }
          }
        val output = temporaryPath("solid-fill-contrast-$name")
        filmstrip.exportOrFail(composition, ExportSpec(), output)
        return output
      }

      val plain = exportedWith("plain", null)
      val firmer = exportedWith("firmer", FIRMER)

      val graded = frameOf(firmer, PHOTO * MIDDLE)
      assertClose(graded.average(0.5f, 0.05f), teal, "top bar")
      assertClose(graded.average(0.5f, 0.95f), teal, "bottom bar")

      val before = frameOf(plain, PHOTO * MIDDLE).average(0.5f, 0.5f)
      val after = graded.average(0.5f, 0.5f)
      withClue("the contrast never reached the picture, which read $before plain and $after graded") {
        (distance(before, after) > COLOR_TOLERANCE).shouldBeTrue()
      }

      remove(plain)
      remove(firmer)
    }

  @Test
  fun `leaves the letterbox bars black by default`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.ofPath(landscape)) { trim(0.seconds, 1.seconds) }
          effects { crop(AspectRatio.Square, Fit.Contain) }
        }

      val output = temporaryPath("black-fill")
      filmstrip.exportOrFail(composition, ExportSpec(), output)

      assertClose(samplePixel(output, 0.5f, 0.05f), BLACK, "top bar")
      assertClose(samplePixel(output, 0.5f, 0.95f), BLACK, "bottom bar")

      remove(output)
    }

  @Test
  fun `blurs the letterbox bars from the clip's own frame`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.ofPath(landscape)) { trim(0.seconds, 1.seconds) }
          fill(Fill.Blur)
          effects { crop(AspectRatio.Square, Fit.Contain) }
        }

      val output = temporaryPath("blurred-fill")
      filmstrip.exportOrFail(composition, ExportSpec(), output)

      val near = samplePixel(output, 0.15f, 0.05f)
      val far = samplePixel(output, 0.85f, 0.05f)

      near shouldNotBe BLACK
      withClue("expected the blur to vary across the bar, got $near and $far") {
        (distance(near, far) > COLOR_TOLERANCE).shouldBeTrue()
      }

      remove(output)
    }

  @Test
  fun `keeps the clip sharp under a blurred fill`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")

      suspend fun exportedWith(fill: Fill): String {
        val composition =
          compositionOf {
            clip(MediaSource.ofPath(landscape)) { trim(0.seconds, 1.seconds) }
            fill(fill)
            effects { crop(AspectRatio.Square, Fit.Contain) }
          }
        val output = temporaryPath("blurred-sharp-${fill::class.simpleName}")
        filmstrip.exportOrFail(composition, ExportSpec(), output)
        return output
      }

      val blurred = exportedWith(Fill.Blur)
      val reference = exportedWith(Fill.Black)

      BAR_CENTRES.forEach { x ->
        assertClose(samplePixel(blurred, x, 0.5f), samplePixel(reference, x, 0.5f), "the clip at $x")
      }

      remove(blurred)
      remove(reference)
    }

  @Test
  fun `dims the letterbox bars proportionally`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")

      suspend fun exportedWith(
        name: String,
        fill: Fill,
      ): String {
        val composition =
          compositionOf {
            clip(MediaSource.ofPath(landscape)) { trim(0.seconds, 1.seconds) }
            fill(fill)
            effects { crop(AspectRatio.Square, Fit.Contain) }
          }
        val output = temporaryPath("dim-$name")
        filmstrip.exportOrFail(composition, ExportSpec(), output)
        return output
      }

      val undimmed = exportedWith("undimmed", Fill.Blur)
      val halfDimmed = exportedWith("half", Fill.Blurred(dim = 0.5f))

      val full = samplePixel(undimmed, 0.15f, 0.05f)
      val half = samplePixel(halfDimmed, 0.15f, 0.05f)
      val ratio = luminance(half).toFloat() / luminance(full).toFloat()

      withClue("expected half dim near half brightness, got $ratio ($full -> $half)") {
        (ratio in 0.35f..0.65f).shouldBeTrue()
      }

      remove(undimmed)
      remove(halfDimmed)
    }

  @Test
  fun `writes no bars when the fill cannot be seen`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")
      val magenta = Triple(0xFF, 0x00, 0xFF)

      val composition =
        compositionOf {
          clip(MediaSource.ofPath(landscape)) { trim(0.seconds, 1.seconds) }
          fill(Fill.Solid(ArgbColor(magenta.toArgb())))
          effects { crop(AspectRatio.Square, Fit.Crop) }
        }

      val output = temporaryPath("crop-fill")
      filmstrip.exportOrFail(composition, ExportSpec(), output)

      withClue("the fill leaked into the top edge") {
        (distance(samplePixel(output, 0.5f, 0.02f), magenta) > COLOR_TOLERANCE).shouldBeTrue()
      }
      withClue("the fill leaked into the bottom edge") {
        (distance(samplePixel(output, 0.5f, 0.98f), magenta) > COLOR_TOLERANCE).shouldBeTrue()
      }

      remove(output)
    }

  private companion object {
    const val FIRMER = 1.5f
  }
}

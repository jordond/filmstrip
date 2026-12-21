package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.graphics.Color
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.color.Contrast
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HDR_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.test.assumeDecodesTenBitHevc
import dev.jordond.filmstrip.test.assumeEncodesHdr
import dev.jordond.filmstrip.test.encodesHdr
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.math.abs
import kotlin.test.Test

class AndroidFillMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aSolidFillWritesBarsOfItsOwnColor() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val written = magentaExport(source, listOf(squareCrop()))

      val bar = written.averageAt(CENTRE_X, BAR_Y)
      withClue("bar $bar is not magenta") { (colorDistance(bar, MAGENTA) < COLOR_TOLERANCE) shouldBe true }
    }

  @Test
  fun aCompositionBrightnessLeavesASolidFillsBarsUntouched() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val plain = magentaExport(source, listOf(squareCrop()))
      val dimmed = magentaExport(source, listOf(squareCrop(), Brightness(0.5f)))

      val bar = dimmed.averageAt(CENTRE_X, BAR_Y)
      withClue("bar $bar is not magenta") { (colorDistance(bar, MAGENTA) < COLOR_TOLERANCE) shouldBe true }

      val brightCentre = plain.averageAt(CENTRE_X, CENTRE_Y).luminance()
      val dimCentre = dimmed.averageAt(CENTRE_X, CENTRE_Y).luminance()
      withClue("the centre did not darken: $dimCentre against $brightCentre") {
        (dimCentre < brightCentre) shouldBe true
      }
    }

  @Test
  fun aCompositionContrastLeavesASolidFillsBarsUntouched() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val plain = magentaExport(source, listOf(squareCrop()))
      val graded = magentaExport(source, listOf(squareCrop(), Contrast(0.5f)))

      val bar = graded.averageAt(CENTRE_X, BAR_Y)
      withClue("bar $bar is not magenta") { (colorDistance(bar, MAGENTA) < COLOR_TOLERANCE) shouldBe true }

      val before = plain.averageAt(COLOR_BAR_X, CENTRE_Y)
      val after = graded.averageAt(COLOR_BAR_X, CENTRE_Y)
      withClue("the frame inside the bars did not change: $after against $before") {
        (colorDistance(before, after) > GRADE_SHIFT) shouldBe true
      }
    }

  @Test
  fun aBlackFillStaysBlackThroughToneMapping() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HDR_CLIP)
      assumeDecodesTenBitHevc()
      val bitmap =
        probe.frame(
          export(source, effects = listOf(squareCrop()), fill = Fill.Black, hdr = HdrMode.ToneMapToSdr),
        )

      val bar = bitmap.averageAt(CENTRE_X, BAR_Y)
      withClue("bar $bar is not black") {
        (bar.red < BLACK_CEILING && bar.green < BLACK_CEILING && bar.blue < BLACK_CEILING) shouldBe true
      }
    }

  @Test
  fun aBlurredFillIsNeitherBlackNorFlat() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val bitmap = probe.frame(export(source, effects = listOf(squareCrop()), fill = Fill.Blurred()))

      val left = bitmap.averageAt(LEFT_X, BAR_Y)
      val right = bitmap.averageAt(RIGHT_X, BAR_Y)

      withClue("blurred bar $left reads as black") {
        (left.red > BLACK_CEILING || left.green > BLACK_CEILING || left.blue > BLACK_CEILING) shouldBe true
      }
      withClue("two points in the blurred bar read the same: $left, $right") {
        (colorDistance(left, right) > FLAT_TOLERANCE) shouldBe true
      }
    }

  @Test
  fun aMidRangeDimLandsMidRangeNotAtAnEndpoint() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val undimmed = probe.frame(export(source, effects = listOf(squareCrop()), fill = Fill.Blurred(dim = 0f)))
      val halfDimmed = probe.frame(export(source, effects = listOf(squareCrop()), fill = Fill.Blurred(dim = 0.5f)))

      val bright = undimmed.averageAt(CENTRE_X, BAR_Y).luminance()
      val half = halfDimmed.averageAt(CENTRE_X, BAR_Y).luminance()
      withClue("the undimmed bar reads as black, nothing to compare against") { (bright > BLACK_CEILING) shouldBe true }

      val ratio = half.toFloat() / bright
      withClue("half dim landed at $ratio of undimmed, not mid-range") { (ratio in DIM_RATIO_RANGE) shouldBe true }
    }

  @Test
  fun aBlurredFillsSharpCentreStillMatchesTheSource() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val plain = probe.frame(export(source, effects = emptyList(), fill = Fill.Black))
      val contained = probe.frame(export(source, effects = listOf(squareCrop()), fill = Fill.Blurred()))

      val distance = colorDistance(plain.averageAt(CENTRE_X, CENTRE_Y), contained.averageAt(CENTRE_X, CENTRE_Y))
      withClue("the sharp centre drifted from the source by $distance") { (distance < COLOR_TOLERANCE) shouldBe true }
    }

  @Test
  fun aSolidFillOnHdrIsWrittenAtGraphicsWhiteNotAtThePanelPeak() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HDR_CLIP)
      probe.filmstrip.assumeEncodesHdr()

      val white = probe.frame(export(source, listOf(squareCrop()), Fill.White, HdrMode.KeepHdr))
      val grey = probe.frame(export(source, listOf(squareCrop()), Fill.Solid(GREY_ARGB), HdrMode.KeepHdr))

      val bright = white.averageAt(CENTRE_X, BAR_Y).luminance()
      val mid = grey.averageAt(CENTRE_X, BAR_Y).luminance()
      withClue("the white bar reads as black, nothing to compare against") { (bright > BLACK_CEILING) shouldBe true }

      val ratio = mid.toFloat() / bright
      val expected = signalSumOf(GREY_ARGB) / signalSumOf(WHITE_ARGB)
      withClue("a mid grey landed at $ratio of white where its signal gives $expected") {
        abs(ratio - expected) shouldBeLessThanOrEqual HDR_GREY_RATIO_TOLERANCE
      }
    }

  @Test
  fun aBlurredFillOnHdrDimsOnTheSignalNotTheLight() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HDR_CLIP)
      assumeTrue(
        "a kept grade needs an HDR encoder and this device advertises none, so the cover's blur on the SDR signal is " +
          "not read here. Where one exists the retriever still tone maps the export unspecified, so only the dim's " +
          "direction can be read, not an exact blurPlane figure",
        probe.filmstrip.encodesHdr(),
      )

      val undimmed = probe.frame(export(source, listOf(squareCrop()), Fill.Blurred(dim = 0f), HdrMode.KeepHdr))
      val halfDimmed = probe.frame(export(source, listOf(squareCrop()), Fill.Blurred(dim = 0.5f), HdrMode.KeepHdr))

      val bright = undimmed.averageAt(CENTRE_X, BAR_Y).luminance()
      val half = halfDimmed.averageAt(CENTRE_X, BAR_Y).luminance()
      withClue("the undimmed bar reads as black, nothing to compare against") { (bright > BLACK_CEILING) shouldBe true }
      withClue("the half dimmed bar read $half against $bright undimmed") { (half < bright) shouldBe true }
    }

  @Test
  fun aBlackFillStaysBlackWhenHdrIsKept() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HDR_CLIP)
      probe.filmstrip.assumeEncodesHdr()

      val kept = probe.frame(export(source, listOf(squareCrop()), Fill.Black, HdrMode.KeepHdr))
      val bar = kept.averageAt(CENTRE_X, BAR_Y)
      withClue("bar $bar is not black on an export that kept its HDR grade") {
        (bar.red < BLACK_CEILING && bar.green < BLACK_CEILING && bar.blue < BLACK_CEILING) shouldBe true
      }
    }

  private fun signalSumOf(color: ArgbColor): Float = HdrTransfer.Pq.signalFromNits(authoredHdrNits(color)).sum()

  private fun squareCrop(): EffectSpec = Crop(AspectRatio.Square, fit = Fit.Contain)

  private suspend fun export(
    source: MediaSource,
    effects: List<EffectSpec>,
    fill: Fill,
    hdr: HdrMode = HdrMode.Auto,
  ): File {
    val composition = Composition(listOf(Track(listOf(Clip(source)))), effects, fill = fill)
    return probe.export(composition, ExportSpec(hdr = hdr))
  }

  private suspend fun magentaExport(
    source: MediaSource,
    effects: List<EffectSpec>,
  ): Written {
    val composition = Composition(listOf(Track(listOf(Clip(source)))), effects, fill = Fill.Solid(MAGENTA_ARGB))
    return probe.written(composition, ExportSpec())
  }

  private fun Written.averageAt(
    fx: Float,
    fy: Float,
  ): Rgb {
    val (red, green, blue) = rgbAt(fx, fy)
    return Rgb(red, green, blue)
  }

  private fun Bitmap.averageAt(
    fx: Float,
    fy: Float,
  ): Rgb {
    val left = ((width - PATCH) * fx).toInt().coerceIn(0, width - PATCH)
    val top = ((height - PATCH) * fy).toInt().coerceIn(0, height - PATCH)
    var red = 0
    var green = 0
    var blue = 0
    for (x in left until left + PATCH) {
      for (y in top until top + PATCH) {
        val pixel = getPixel(x, y)
        red += Color.red(pixel)
        green += Color.green(pixel)
        blue += Color.blue(pixel)
      }
    }
    val pixels = PATCH * PATCH
    return Rgb(red / pixels, green / pixels, blue / pixels)
  }

  private fun colorDistance(
    a: Rgb,
    b: Rgb,
  ): Int = kotlin.math.abs(a.red - b.red) + kotlin.math.abs(a.green - b.green) + kotlin.math.abs(a.blue - b.blue)

  private class Rgb(
    val red: Int,
    val green: Int,
    val blue: Int,
  ) {
    fun luminance(): Int = red + green + blue

    override fun toString(): String = "($red, $green, $blue)"
  }

  private companion object {
    const val PATCH = 8

    const val BAR_Y = 0.05f
    const val CENTRE_X = 0.5f
    const val CENTRE_Y = 0.5f
    const val LEFT_X = 0.15f
    const val RIGHT_X = 0.85f

    const val COLOR_BAR_X = 0.19f

    val MAGENTA_ARGB = ArgbColor(0xFFFF00FF)
    val GREY_ARGB = ArgbColor(0xFF808080)
    val MAGENTA = Rgb(255, 0, 255)

    const val BLACK_CEILING = 12
    const val COLOR_TOLERANCE = 30
    const val GRADE_SHIFT = 60
    const val FLAT_TOLERANCE = 20
    val DIM_RATIO_RANGE = 0.35f..0.65f

    val WHITE_ARGB = ArgbColor(0xFFFFFFFF)

    const val HDR_GREY_RATIO_TOLERANCE = 0.03f
  }
}

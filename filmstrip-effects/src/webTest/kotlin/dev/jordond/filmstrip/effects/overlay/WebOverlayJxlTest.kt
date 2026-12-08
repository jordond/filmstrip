@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.effect.OverlaySource
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageBitmap
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.pictureColorFromDecodedCicp
import dev.jordond.filmstrip.test.JxlPicture
import dev.jordond.filmstrip.test.JxlPictures
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.unsafeCast
import kotlin.math.abs
import kotlin.test.Test

class WebOverlayJxlTest {
  @Test
  fun anOrientedJxlDrawsUprightOnce() =
    runTest {
      if (!decodes()) return@runTest
      for (jxl in listOf(JxlPictures.ORIENTATION_6, JxlPictures.ORIENTATION_5)) {
        val picture = decoded(jxl)
        val codes = codesOf(picture)

        withClue("${jxl.name} size") { picture.shownSize shouldBe Size(jxl.height, jxl.width) }
        withClue("${jxl.name} top") { near(codes.at(picture.shownSize, 2, 1), RED) shouldBe true }
        withClue("${jxl.name} bottom") { near(codes.at(picture.shownSize, 2, 6), BLUE) shouldBe true }
      }
    }

  @Test
  fun aDisplayP3JxlKeepsItsCodesAndNamesItsColour() =
    runTest {
      if (!decodes()) return@runTest
      val picture = decoded(JxlPictures.DISPLAY_P3)

      withClue("codes") { near(codesOf(picture).at(picture.size, 8, 8), P3_CODES) shouldBe true }
      withClue("colour") { picture.color shouldBe pictureColorFromDecodedCicp(12, 13, 0, true) }
      picture.color.shouldNotBeNull()
      picture.limits shouldBe emptyList()
    }

  @Test
  fun anSrgbJxlNeedsNoColour() =
    runTest {
      if (!decodes()) return@runTest
      val picture = decoded(JxlPictures.SRGB)

      picture.color shouldBe null
      withClue("codes") { near(codesOf(picture).at(picture.size, 8, 8), P3_CODES) shouldBe true }
    }

  @Test
  fun aJxlDeeperThanEightBitsReportsPrecisionReduced() =
    runTest {
      if (!decodes()) return@runTest

      decoded(JxlPictures.RAMP_8).limits.map { it.reason } shouldBe emptyList()
      for (jxl in listOf(JxlPictures.RAMP_10, JxlPictures.RAMP_12, JxlPictures.RAMP_16)) {
        withClue(jxl.name) { decoded(jxl).limits.map { it.reason } shouldBe listOf(DegradationReason.PrecisionReduced) }
      }
    }

  @Test
  fun anIccTaggedJxlNamesItsColourOrLandsConvertedWithItsPrimaries() =
    runTest {
      if (!decodes()) return@runTest
      val picture = decoded(JxlPictures.ICC_TAGGED)
      val codes = codesOf(picture)
      val limits = picture.limits.map { it.reason }

      withClue("limits ${picture.color} $limits") {
        if (picture.color == null) {
          limits shouldBe listOf(DegradationReason.ColorSpaceConverted)
        } else {
          limits shouldBe emptyList()
        }
      }
      withClue("left") { near(codes.at(picture.size, 1, 2), RED) shouldBe true }
      withClue("right") { near(codes.at(picture.size, 6, 2), BLUE) shouldBe true }
    }

  @Test
  fun anIccJxlWithMidRangeCodesEitherKeepsThemOrMovesEveryOne() =
    runTest {
      if (!decodes()) return@runTest
      val picture = decoded(JxlPictures.ICC_DISPLAY_P3_MID)
      val codes = codesOf(picture)
      val left = codes.at(picture.size, 1, 2)
      val right = codes.at(picture.size, 6, 2)

      if (picture.color != null) {
        withClue("named left $left") { near(left, ORANGE, NAMED_TOLERANCE) shouldBe true }
        withClue("named right $right") { near(right, GREEN, NAMED_TOLERANCE) shouldBe true }
        picture.limits shouldBe emptyList()
      } else {
        picture.limits.map { it.reason } shouldBe listOf(DegradationReason.ColorSpaceConverted)
        withClue("converted left $left") { moved(left, ORANGE) shouldBe true }
        withClue("converted right $right") { moved(right, GREEN) shouldBe true }
      }
    }

  @Test
  fun aDecoderThatCannotReadJxlConvertsToSrgbAndSaysSo() =
    runTest {
      if (!decodes()) return@runTest
      val probe = imageDecoderSupports
      imageDecoderSupports = { false }
      try {
        val picture = decoded(JxlPictures.DISPLAY_P3)

        picture.source.shouldBeInstanceOf<OverlaySource.Image>()
        picture.color shouldBe null
        picture.limits.map { it.reason } shouldBe listOf(DegradationReason.ColorSpaceConverted)
        val codes = codesOf(picture)
        withClue("a P3 colour read as sRGB is further out than Chrome's conversion") {
          (
            codes.at(picture.size, 8, 8).zip(P3_CODES).sumOf { (read, stored) ->
              abs(read - stored)
            } > CONVERTED_SHIFT
          ) shouldBe
            true
        }
      } finally {
        imageDecoderSupports = probe
      }
    }

  private suspend fun decodes(): Boolean =
    imageDecoderSupports("image/jxl").also {
      if (!it) println("SKIPPED JPEG XL decode case: ${userAgent()} cannot decode image/jxl")
    }

  private suspend fun decoded(jxl: JxlPicture): OverlayPicture {
    val source = ImageSource.ofBytes(jxl.bytes())
    val images = OverlayImages()
    images.preload(source)
    return images[source].shouldBeInstanceOf<OverlayDecode.Decoded>().picture
  }

  private fun codesOf(picture: OverlayPicture): ByteArray =
    when (val source = picture.source) {
      is OverlaySource.Codes -> source.codes
      is OverlaySource.Image -> codesOf(source.image.unsafeCast<ImageBitmap>()).shouldNotBeNull()
      is OverlaySource.Samples -> error("a JPEG XL is drawn from eight-bit codes")
    }

  private fun ByteArray.at(
    size: Size,
    x: Int,
    y: Int,
  ): List<Int> = List(RGB) { this[(y * size.width + x) * CHANNELS + it].toInt() and BYTE }

  private fun near(
    read: List<Int>,
    expected: List<Int>,
    tolerance: Int = TOLERANCE,
  ): Boolean = read.zip(expected).all { (a, b) -> abs(a - b) <= tolerance }

  private fun moved(
    read: List<Int>,
    stored: List<Int>,
  ): Boolean = read.zip(stored).sumOf { (a, b) -> abs(a - b) } > MOVED_BY

  private companion object {
    val ORANGE = listOf(230, 110, 40)
    val GREEN = listOf(40, 180, 120)
    const val NAMED_TOLERANCE = 6
    const val MOVED_BY = 20
    val RED = listOf(255, 0, 0)
    val BLUE = listOf(0, 0, 255)
    val P3_CODES = listOf(193, 63, 32)
    const val RGB = 3
    const val CHANNELS = 4
    const val BYTE = 0xFF
    const val TOLERANCE = 40
    const val CONVERTED_SHIFT = 12
  }
}

internal fun userAgent(): String = js("navigator.userAgent")

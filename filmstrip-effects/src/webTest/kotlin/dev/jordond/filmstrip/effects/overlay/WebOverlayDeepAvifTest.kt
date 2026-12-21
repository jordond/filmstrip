package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.ycbcrToRgb
import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.effect.OverlaySource
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.pictureYcbcrCoding
import dev.jordond.filmstrip.test.DeepAvifPicture
import dev.jordond.filmstrip.test.DeepAvifPictures
import dev.jordond.filmstrip.test.DeepAvifQuadrant
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test

class WebOverlayDeepAvifTest {
  @Test
  fun everyDeepAvifDrawsTheEvaluatorsSamplesForItsOwnCodes() =
    runTest {
      for (avif in DeepAvifPictures.OPAQUE) {
        val picture = decoded(avif)
        val coding = pictureYcbcrCoding(avif.bytes()).shouldNotBeNull()

        withClue("${avif.name} size") { picture.size shouldBe Size(avif.width, avif.height) }
        withClue("${avif.name} limits") { picture.limits.map { it.reason } shouldBe emptyList() }
        avif.quadrants.forEachIndexed { index, quadrant ->
          val expected =
            ycbcrToRgb(coding.reading, quadrant.y, quadrant.cb, quadrant.cr, avif.bitDepth, coding.fullRange)
          val drawn = samplesAt(picture, avif, index)
          for (channel in 0 until RGB) {
            withClue("${avif.name} quadrant $index channel $channel") {
              (abs(drawn[channel] - expected[channel] * TOP) <= 1.0) shouldBe true
              (abs(drawn[channel] - colourOf(quadrant, channel) * EIGHT_BIT_STEP) <= DRAWN_TOLERANCE) shouldBe true
            }
          }
        }
      }
    }

  @Test
  fun aDeepAvifIsNotMadeOfEightBitCodes() {
    for (avif in DeepAvifPictures.OPAQUE) {
      withClue(avif.name) { avif.quadrants.any { it.y % (1 shl (avif.bitDepth - EIGHT)) != 0 } shouldBe true }
    }
  }

  @Test
  fun anAvifWithAlphaKeepsTheEightBitDecode() =
    runTest {
      val picture = decoded(DeepAvifPictures.ALPHA_10)

      picture.limits.map { it.reason } shouldBe listOf(DegradationReason.PrecisionReduced)
    }

  @Test
  fun aDecoderThatCannotReadAvifKeepsTheEightBitDecode() =
    runTest {
      val probe = imageDecoderSupports
      imageDecoderSupports = { false }
      try {
        val picture = decoded(DeepAvifPictures.Q420_10)

        picture.limits.map { it.reason } shouldBe listOf(DegradationReason.PrecisionReduced)
        picture.source.shouldBeInstanceOf<OverlaySource.Image>()
      } finally {
        imageDecoderSupports = probe
      }
    }

  private suspend fun decoded(avif: DeepAvifPicture): OverlayPicture {
    val source = ImageSource.ofBytes(avif.bytes())
    val images = OverlayImages()
    images.preload(source)
    return images[source].shouldBeInstanceOf<OverlayDecode.Decoded>().picture
  }

  private fun samplesAt(
    picture: OverlayPicture,
    avif: DeepAvifPicture,
    quadrant: Int,
  ): List<Int> {
    val samples = picture.source.shouldBeInstanceOf<OverlaySource.Samples>().samples
    val x = picture.size.width * (2 * (quadrant % 2) + 1) / 4
    val y = picture.size.height * (2 * (quadrant / 2) + 1) / 4
    withClue("${avif.name} holds a raster") { samples.size shouldBe picture.size.width * picture.size.height * 4 }
    return List(RGB) { samples[(y * picture.size.width + x) * 4 + it].toInt() and SAMPLE_MASK }
  }

  private fun colourOf(
    quadrant: DeepAvifQuadrant,
    channel: Int,
  ): Int = listOf(quadrant.red, quadrant.green, quadrant.blue)[channel]

  private companion object {
    const val RGB = 3
    const val EIGHT = 8
    const val TOP = 65535.0
    const val EIGHT_BIT_STEP = 257
    const val SAMPLE_MASK = 0xFFFF
    const val DRAWN_TOLERANCE = 3.0 * EIGHT_BIT_STEP
  }
}

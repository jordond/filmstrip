package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.BASELINE
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.CHANNELS
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.FRAME
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.FRAME_RECT
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.RASTER
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.SPAN
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.at
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.decodeHex
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.pixels
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.stepFor
import dev.jordond.filmstrip.effects.renderingContext
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.media.ImageSource
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.CoreImage.CIColor
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import kotlin.math.abs
import kotlin.test.Test

@OptIn(ExperimentalForeignApi::class)
class OverlayBlendHardwareTest {
  @Test
  fun `blends a soft edge by its own alpha`() {
    val context = renderingContext()

    listOf(1f, HALF, QUARTER_OPACITY).forEach { opacity ->
      val band = softBand(opacity, context)
      band.expected.indices.forEach { channel ->
        withClue("a soft edge at $opacity drew ${band.drawn} where its own alpha asks for ${band.expected}") {
          band.drawn[channel] shouldBe (band.expected[channel] plusOrMinus CODE_DRIFT)
        }
      }
    }
  }

  @Test
  fun `blends on the frame's own codes rather than sRGB's`() {
    val context = renderingContext()

    listOf(1f, HALF).forEach { opacity ->
      val band = softBand(opacity, context)
      withClue(
        "at $opacity the frame's codes ask for ${band.expected} and sRGB's for ${band.inSrgb}, too close to tell",
      ) {
        band.expected.indices.any { abs(band.expected[it] - band.inSrgb[it]) > CODE_DRIFT } shouldBe true
      }
    }
  }

  private fun softBand(
    opacity: Float,
    context: CIContext,
  ): SoftBand {
    val overlay = ImageOverlay(SOFT, Corner.TopStart, opacity = opacity)
    val rect = overlay.placedOn(FRAME, RASTER).rectOn(FRAME)
    val middle = (rect.top + rect.bottom) / 2f
    val band = offsetOf(rect.left + rect.width * THREE_QUARTERS_ACROSS, middle)
    val solid = offsetOf(rect.left + rect.width * QUARTER_ACROSS, middle)
    val sampled = withClue("the watermark was not drawn") { overlay.frameAt(BASELINE, SPAN).shouldNotBeNull() }.opacity
    val coverage = SOFT_ALPHA * sampled

    val opaqueStep = stepFor(ImageOverlay(SOFT, Corner.TopStart))
    val plain = pixels(fill(), context)
    val opaque = pixels(opaqueStep.apply(fill(), at(BASELINE)), context)
    val drawn = pixels(stepFor(overlay).apply(fill(), at(BASELINE)), context)
    val plainSrgb = pixels(fill(), context, kCGColorSpaceSRGB)
    val opaqueSrgb = pixels(opaqueStep.apply(fill(), at(BASELINE)), context, kCGColorSpaceSRGB)
    val blendedSrgb =
      List(COLOR_CHANNELS) { plainSrgb[band + it] + coverage * (opaqueSrgb[solid + it] - plainSrgb[band + it]) }

    return SoftBand(
      drawn = List(COLOR_CHANNELS) { drawn[band + it] },
      expected = List(COLOR_CHANNELS) { plain[band + it] + coverage * (opaque[solid + it] - plain[band + it]) },
      inSrgb = codesOf(blendedSrgb, context),
    )
  }

  private class SoftBand(
    val drawn: List<Float>,
    val expected: List<Float>,
    val inSrgb: List<Float>,
  )

  private fun offsetOf(
    xFraction: Float,
    yFraction: Float,
  ): Int = ((yFraction * FRAME.height).toInt() * FRAME.width + (xFraction * FRAME.width).toInt()) * CHANNELS

  private fun codesOf(
    srgb: List<Float>,
    context: CIContext,
  ): List<Float> {
    val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB)
    val color =
      CIColor.colorWithRed(
        srgb[0].toDouble(),
        green = srgb[1].toDouble(),
        blue = srgb[2].toDouble(),
        alpha = 1.0,
        colorSpace = space,
      )
    CGColorSpaceRelease(space)
    val flat = CIImage(color = withClue("no sRGB color") { color.shouldNotBeNull() }).imageByCroppingToRect(FRAME_RECT)

    return pixels(flat, context).take(COLOR_CHANNELS)
  }

  private fun fill(): CIImage = CIImage(color = FILL).imageByCroppingToRect(FRAME_RECT)

  private companion object {
    const val COLOR_CHANNELS = 3
    const val HALF = 0.5f
    const val QUARTER_OPACITY = 0.25f

    const val QUARTER_ACROSS = 0.25f
    const val THREE_QUARTERS_ACROSS = 0.75f

    const val CODE_DRIFT = 2f / 255f

    val FILL: CIColor = CIColor.colorWithRed(0.2, 0.45, 0.3)

    val SOFT =
      ImageSource.ofBytes(
        (
          "89504e470d0a1a0a0000000d49484452000000040000000208060000007fa87d63000000144944415478da63f8cf" +
            "c0f01f8a1b4098015d0000f8400df5d23cb3380000000049454e44ae426082"
        ).decodeHex(),
      )
    const val SOFT_ALPHA = 0x80 / 255f
  }
}

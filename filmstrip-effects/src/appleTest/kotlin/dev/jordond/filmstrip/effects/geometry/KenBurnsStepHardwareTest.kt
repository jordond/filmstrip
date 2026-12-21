package dev.jordond.filmstrip.effects.geometry

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.FrameInfo
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.renderingContext
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.motion.Easing
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIColor
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.kCIFormatRGBA8
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class KenBurnsStepHardwareTest {
  private val resolver = BuiltInEffectResolver()

  @Test
  fun `cuts out the region the shared interpolation names`() {
    val context = renderingContext()

    listOf(0.0, 0.4, 0.5, 0.6, 1.0).forEach { fraction -> assertRegion(PAN, fraction, context) }
  }

  @Test
  fun `paces the region along the curve it was given`() {
    val context = renderingContext()

    CURVES.forEach { easing ->
      val pan = KenBurns(CURVED_FROM, CURVED_TO, easing)

      CURVED_FRACTIONS.forEach { fraction -> assertRegion(pan, fraction, context) }
    }
  }

  @Test
  fun `hands back a frame the size of the one it was given`() {
    val step = stepFor(PAN)

    listOf(0.0, 0.4, 0.6, 1.0).forEach { fraction ->
      val drawn = step.apply(frame(), FrameInfo(ATTRIBUTES, SPAN_START + SPAN_LENGTH * fraction))

      drawn.extent.useContents {
        withClue("the pan handed back ${size.width}x${size.height} at $fraction") {
          (abs(size.width - FRAME.width) < 1.0 && abs(size.height - FRAME.height) < 1.0) shouldBe true
        }
      }
    }
  }

  private fun assertRegion(
    pan: KenBurns,
    fraction: Double,
    context: CIContext,
  ) {
    val time = SPAN_START + SPAN_LENGTH * fraction
    val region = pan.regionAt(time, SPAN)
    val expected = ((BOUNDARY - region.left) / region.width).coerceIn(0f, 1f)

    val drawn = stepFor(pan).apply(frame(), FrameInfo(ATTRIBUTES, time))
    val measured = redFraction(drawn, context)

    withClue("at $fraction of a ${pan.easing} pan the region $region should leave $expected red, measured $measured") {
      (abs(measured - expected) < TOLERANCE) shouldBe true
    }
  }

  private fun stepFor(spec: KenBurns) =
    resolver
      .resolve(spec, CAPABILITIES, ATTRIBUTES)
      .shouldBeInstanceOf<EffectResolution.Resolved>()
      .effect.step

  private fun frame(): CIImage {
    val whole = CGRectMake(0.0, 0.0, FRAME.width.toDouble(), FRAME.height.toDouble())
    val left = CGRectMake(0.0, 0.0, FRAME.width * BOUNDARY.toDouble(), FRAME.height.toDouble())
    val blue = CIImage(color = CIColor.blueColor).imageByCroppingToRect(whole)
    return CIImage(color = CIColor.redColor).imageByCroppingToRect(left).imageByCompositingOverImage(blue)
  }

  private fun redFraction(
    image: CIImage,
    context: CIContext,
  ): Float =
    memScoped {
      val rowBytes = FRAME.width * CHANNELS
      val pixels = allocArray<UByteVar>(rowBytes * FRAME.height)
      val space = CGColorSpaceCreateDeviceRGB()
      context.render(
        image = image,
        toBitmap = pixels,
        rowBytes = rowBytes.toLong(),
        bounds = CGRectMake(0.0, 0.0, FRAME.width.toDouble(), FRAME.height.toDouble()),
        format = kCIFormatRGBA8,
        colorSpace = space,
      )
      CGColorSpaceRelease(space)

      var red = 0
      for (row in 0 until FRAME.height) {
        for (column in 0 until FRAME.width) {
          val offset = row * rowBytes + column * CHANNELS
          if (pixels[offset].toInt() > HALF_BYTE && pixels[offset + 2].toInt() < HALF_BYTE) red++
        }
      }
      red.toFloat() / (FRAME.width * FRAME.height)
    }

  private companion object {
    val FRAME = Size(400, 200)

    const val BOUNDARY = 0.5f

    val PAN =
      KenBurns(
        from = NormalizedRect(0f, 0f, 0.25f, 1f),
        to = NormalizedRect(0.75f, 0f, 1f, 1f),
        easing = Easing.Linear,
      )

    val CURVED_FROM = NormalizedRect(0.25f, 0f, 0.5f, 1f)
    val CURVED_TO = NormalizedRect(0.5f, 0f, 0.75f, 1f)

    val CURVES = Easing.entries.filter { it != Easing.Linear }

    val CURVED_FRACTIONS = listOf(0.25, 0.4, 0.6, 0.75)

    val SPAN_START = 2.seconds
    val SPAN_LENGTH = 4.seconds
    val SPAN = TimeRange.of(SPAN_START, SPAN_START + SPAN_LENGTH)

    const val TOLERANCE = 0.02f
    const val CHANNELS = 4
    const val HALF_BYTE = 128

    val ATTRIBUTES =
      Attributes(
        inputSize = FRAME,
        outputSize = FRAME,
        layoutSize = FRAME,
        colorSpace = ColorSpace.Bt709,
        hdrTransfer = null,
        frameRate = FrameRate.of(30),
        span = SPAN,
        opaque = NormalizedRect.Full,
        previewClock = null,
        storedSize = FRAME,
      )

    val CAPABILITIES =
      RenderCapabilities(
        api = RenderApi.Metal,
        supportsFragmentShader = true,
        supportsComputeShader = true,
        supportsHdr = false,
        colorSpaces = setOf(ColorSpace.Bt709),
        maxTextureSize = 8_192,
        features = emptySet(),
      )
  }
}

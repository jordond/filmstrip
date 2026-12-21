package dev.jordond.filmstrip.effects.color

import dev.jordond.filmstrip.color.sdrSignalFromHlgSignal
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.renderingContext
import dev.jordond.filmstrip.media.ColorSpace
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test

@OptIn(ExperimentalForeignApi::class)
class CoreImageColorHardwareTest : CoreImageColorCase() {
  @Test
  fun `a contrast draws what the shared matrix says`() {
    val context = renderingContext()

    assertDraws(Contrast(FIRMER), context)
  }

  @Test
  fun `a saturation draws what the shared matrix says`() {
    val context = renderingContext()

    assertDraws(Saturation(MUTED), context)
  }

  @Test
  fun `a hand-written matrix draws what the shared matrix says`() {
    val context = renderingContext()

    assertDraws(MIXED, context)
  }

  @Test
  fun `a brightness scales the frame's own codes rather than sRGB's`() {
    val context = renderingContext()

    assertMovesOwnCodes(Brightness(HALF), flat(), context)
  }

  @Test
  fun `a contrast moves the frame's own codes rather than sRGB's`() {
    val context = renderingContext()

    assertMovesOwnCodes(Contrast(FIRMER), inCodes(CONTRAST_TO_BLACK), context)
  }

  @Test
  fun `a saturation moves the frame's own codes rather than sRGB's`() {
    val context = renderingContext()

    assertMovesOwnCodes(Saturation(VIVID), inCodes(SATURATION_TO_BLACK), context)
  }

  @Test
  fun `a hand-written matrix moves the frame's own codes rather than sRGB's`() {
    val context = renderingContext()

    assertMovesOwnCodes(MIXED, inCodes(MIXED_TO_BLACK), context)
  }

  @Test
  fun `a bias leaves a transparent pixel black`() {
    val context = renderingContext()

    val drawn = stepFor(Contrast(0f)).apply(CIImage.emptyImage().imageByCroppingToRect(RECT), FRAME)

    withClue("an offset reached a pixel with no alpha") { read(drawn, context) shouldBe listOf(0, 0, 0, 0) }
  }

  private fun assertDraws(
    spec: EffectSpec,
    context: CIContext,
    frame: CIImage = flat(),
  ): List<Int> {
    val plain = read(frame, context)
    val drawn = read(stepFor(spec).apply(frame, FRAME), context)

    val matrix = checkNotNull(colorMatrixOf(spec)) { "${spec.id} is not a color matrix" }
    val moved = matrix.transform(plain[0] / FULL, plain[1] / FULL, plain[2] / FULL)
    val expected = List(CHANNELS) { channel -> (moved[channel] * FULL).roundToInt() }

    withClue("${spec.id} asks for $expected from a plain $plain, which is inside the tolerance") {
      (expected.indices.sumOf { abs(expected[it] - plain[it]) } > CHANNELS * DRIFT) shouldBe true
    }
    withClue("${spec.id} drew $drawn and the matrix asks for $expected from a plain $plain") {
      expected.indices.all { abs(drawn[it] - expected[it]) <= DRIFT } shouldBe true
    }
    return expected
  }

  private fun assertMovesOwnCodes(
    spec: EffectSpec,
    frame: CIImage,
    context: CIContext,
  ) {
    val expected = assertDraws(spec, context, frame)

    val matrix = checkNotNull(colorMatrixOf(spec)) { "${spec.id} is not a color matrix" }
    val plain = readLight(frame, context, kCGColorSpaceSRGB)
    val moved = matrix.transform(plain[0], plain[1], plain[2])
    val inSrgb =
      readLight(flatIn(moved[0], moved[1], moved[2], kCGColorSpaceSRGB), context, ColorSpace.Bt709.createCodeSpace())
    val srgbExpected = List(CHANNELS) { channel -> (inSrgb[channel] * FULL).roundToInt() }

    withClue(
      "${spec.id} asks for $expected on the frame's codes and $srgbExpected on sRGB's, too close to tell apart",
    ) {
      expected.indices.any { abs(expected[it] - srgbExpected[it]) > 2 * DRIFT } shouldBe true
    }
  }

  private fun inCodes(codes: List<Float>): CIImage =
    flatIn(codes[0], codes[1], codes[2], ColorSpace.Bt709.createCodeSpace())

  private companion object {
    val CONTRAST_TO_BLACK = listOf(0.6f, 0.45f, 0.2f)
    val SATURATION_TO_BLACK = listOf(0.6f, 0.45f, 0.18f)
    val MIXED_TO_BLACK = listOf(0.6f, 0.1f, 0.1f)

    const val DRIFT = 2
  }
}

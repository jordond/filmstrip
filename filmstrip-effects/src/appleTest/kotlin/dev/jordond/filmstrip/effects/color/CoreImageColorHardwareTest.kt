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

/**
 * What the Apple lowering of a color matrix draws, read off the pixels.
 *
 * A flat frame is rendered twice, once untouched and once through the resolved step, and the second
 * reading is checked against the first pushed through [transform]. Nothing here carries a color of
 * its own: whatever the untouched render came back with is what the matrix is asked to move. Both
 * renders are read in the codes of the frame's own BT.709 color space, the values an encoder writes
 * and the ones the other backends mix.
 *
 * The tolerance is a code value or two rather than an encoder's worth, since no encoder runs. Every
 * case works on the middle of the range, where an offset and a gain disagree.
 *
 * On a kept grade the frame is built and read back as float light in linear BT.2020, the primaries
 * an HDR frame arrives in and the ones the other backends mix in, and checked against
 * [transformNits] with reference white at one. The cases there sit above white on one channel and
 * below it on another, which is where the encoded reading and a bare linear one part company. An
 * HLG frame is built and read back as HLG codes instead and checked against the matrix run on
 * [sdrSignalFromHlgSignal] of each code, since Core Image's light for a colored HLG pixel is not a
 * power of that signal.
 */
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

  // A matrix that mixes the channels and carries a bias on each row, which is the arm the named
  // effects only ever reach one half of at a time.
  @Test
  fun `a hand-written matrix draws what the shared matrix says`() {
    val context = renderingContext()

    assertDraws(MIXED, context)
  }

  // Halving the codes sRGB encodes and halving the frame's own BT.709 codes land more than the
  // tolerance apart, so this is the case that says which of the two the matrix ran on.
  @Test
  fun `a brightness scales the frame's own codes rather than sRGB's`() {
    val context = renderingContext()

    assertMovesOwnCodes(Brightness(HALF), flat(), context)
  }

  // Away from black sRGB's curve runs one straight line apart from BT.709's, and a contrast is a
  // straight line too, so the two readings only part where a channel is taken close to black.
  @Test
  fun `a contrast moves the frame's own codes rather than sRGB's`() {
    val context = renderingContext()

    assertMovesOwnCodes(Contrast(FIRMER), inCodes(CONTRAST_TO_BLACK), context)
  }

  // A saturation's rows each sum to one, so it only parts from the sRGB reading where it takes a
  // channel close to black, which takes a factor above one.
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

  // The offset rides in the fourth component of each row vector rather than in the bias vector, so
  // it is multiplied by alpha. Core Image holds a frame premultiplied and a transparent pixel that
  // gained a color here would reach the fill blend as a real one.
  @Test
  fun `a bias leaves a transparent pixel black`() {
    val context = renderingContext()

    val drawn = stepFor(Contrast(0f)).apply(CIImage.emptyImage().imageByCroppingToRect(RECT), FRAME)

    withClue("an offset reached a pixel with no alpha") { read(drawn, context) shouldBe listOf(0, 0, 0, 0) }
  }

  /**
   * Runs [spec]'s step over a flat frame and checks every channel landed where its matrix says.
   */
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

  /**
   * Runs [spec]'s step over [frame] through [assertDraws], then checks the same matrix run on sRGB's
   * codes would land more than twice the tolerance away on some channel, so a draw inside the
   * tolerance of the frame's own codes cannot also be inside it of sRGB's.
   */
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
    // Flat frames in BT.709 codes, each with the one channel its case takes to within a few percent
    // of black. There the same matrix run on sRGB's codes lands at or below zero.
    val CONTRAST_TO_BLACK = listOf(0.6f, 0.45f, 0.2f)
    val SATURATION_TO_BLACK = listOf(0.6f, 0.45f, 0.18f)
    val MIXED_TO_BLACK = listOf(0.6f, 0.1f, 0.1f)

    // Rounding through eight-bit output and back, twice over. Nothing encodes a frame here.
    const val DRIFT = 2
  }
}

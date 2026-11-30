package dev.jordond.filmstrip.effects.color

import dev.jordond.filmstrip.color.HDR_REFERENCE_WHITE_NITS
import dev.jordond.filmstrip.color.PQ_PEAK_NITS
import dev.jordond.filmstrip.color.hlgSignalFromDisplayNits
import dev.jordond.filmstrip.color.pqSignalFromNits
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.FrameInfo
import dev.jordond.filmstrip.effects.renderingContext
import dev.jordond.filmstrip.media.HdrTransfer
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import platform.CoreFoundation.CFStringRef
import platform.CoreGraphics.kCGColorSpaceExtendedLinearITUR_2020
import platform.CoreGraphics.kCGColorSpaceITUR_2100_HLG
import platform.CoreGraphics.kCGColorSpaceITUR_2100_PQ
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration

/**
 * Colour effects on a kept HDR grade: each draws what the shared reading says in light, and clamps at the
 * format's peak and at black.
 */
@OptIn(ExperimentalForeignApi::class)
class CoreImageColorGradeHardwareTest : CoreImageColorCase() {
  @Test
  fun `a contrast on a grade draws what the shared reading says in light`() {
    val context = renderingContext()

    assertDrawsOnGrade(Contrast(FIRMER), HdrTransfer.Pq, context)
    assertDrawsOnHlgCodes(Contrast(FIRMER), context)
  }

  @Test
  fun `a saturation on a grade draws what the shared reading says in light`() {
    val context = renderingContext()

    assertDrawsOnGrade(Saturation(MUTED), HdrTransfer.Pq, context)
  }

  // Core Image decodes HLG through an opto-optical transfer that reads all three channels at once, so a colored
  // pixel's light is not a power of the signal the other backends mix. Only a colored pixel tells the two apart.
  @Test
  fun `a saturation on an hlg grade mixes the shared signal of a colored pixel`() {
    val context = renderingContext()

    assertDrawsOnHlgCodes(Saturation(MUTED), context)
  }

  // A matrix that scales all three channels alike takes the cheap lowering, which multiplies the
  // light rather than moving the frame into the encoded signal and back. It has to land where the
  // shared reading says all the same, whichever type wrote it.
  @Test
  fun `a plain scale on a grade draws what the shared reading says in light`() {
    val context = renderingContext()

    assertDrawsOnGrade(Brightness(FIRMER), HdrTransfer.Pq, context)
    assertDrawsOnHlgCodes(Brightness(FIRMER), context)
    assertDrawsOnGrade(ColorMatrix(rr = MUTED, gg = MUTED, bb = MUTED), HdrTransfer.Pq, context)
  }

  @Test
  fun `a hand-written matrix on a grade draws what the shared reading says in light`() {
    val context = renderingContext()

    assertDrawsOnGrade(MIXED, HdrTransfer.Pq, context)
    assertDrawsOnHlgCodes(MIXED, context)
  }

  // A channel the matrix pushes past the format's peak lands on that peak, and one it pushes below
  // zero lands on black rather than on whatever a power of a negative comes to. HLG runs out first,
  // so it is the arm that shows the ceiling is the transfer's and not white.
  @Test
  fun `a grade clamps at the format's peak and at black`() {
    val context = renderingContext()

    val step = stepFor(Contrast(HARSH), HdrTransfer.Hlg)
    val drawn = readHlgCodes(step.apply(hlgCodes(HLG_EXTREMES), frameOn(HdrTransfer.Hlg)), context)

    withClue("red was not held at the format's peak: ${drawn.toList()}") {
      drawn[0] shouldBe (1f plusOrMinus CODE_DRIFT)
    }
    withClue("blue was not floored at black: ${drawn.toList()}") { drawn[2] shouldBe (0f plusOrMinus CODE_DRIFT) }
  }

  // What pins the reading above. A color named in the PQ color space at reference white comes
  // through the context at one, the HLG signal for the same light does too, and PQ's own peak lands
  // where dividing by reference white puts it, so the SDR signal is a bare power of what the frame
  // holds with no scale in front of it.
  @Test
  fun `reference white in either transfer reads as one`() {
    val context = renderingContext()

    val pq = readLight(grey(pqSignalFromNits(HDR_REFERENCE_WHITE_NITS), kCGColorSpaceITUR_2100_PQ), context)
    val hlgWhite = hlgSignalFromDisplayNits(HDR_REFERENCE_WHITE_NITS)
    val hlg = readLight(grey(hlgWhite, kCGColorSpaceITUR_2100_HLG), context)
    val peak = readLight(grey(pqSignalFromNits(PQ_PEAK_NITS), kCGColorSpaceITUR_2100_PQ), context)

    repeat(CHANNELS) { channel ->
      withClue("PQ reference white read ${pq.toList()}") { pq[channel] shouldBe (1f plusOrMinus WHITE_DRIFT) }
      withClue("HLG reference white read ${hlg.toList()}") { hlg[channel] shouldBe (1f plusOrMinus WHITE_DRIFT) }
    }
    val expectedPeak = PQ_PEAK_NITS / HDR_REFERENCE_WHITE_NITS
    withClue("PQ peak read ${peak.toList()}") { peak[0] shouldBe (expectedPeak plusOrMinus expectedPeak * WHITE_DRIFT) }
  }

  /**
   * Runs [spec]'s step over a flat frame of light on a kept grade and checks every channel landed
   * where [transformNits] says, in units of reference white.
   */
  private fun assertDrawsOnGrade(
    spec: EffectSpec,
    transfer: HdrTransfer,
    context: CIContext,
  ) {
    val plain = readLight(lit(), context, kCGColorSpaceExtendedLinearITUR_2020)
    val drawn =
      readLight(stepFor(spec, transfer).apply(lit(), frameOn(transfer)), context, kCGColorSpaceExtendedLinearITUR_2020)

    val matrix = checkNotNull(colorMatrixOf(spec)) { "${spec.id} is not a color matrix" }
    val moved =
      matrix.transformNits(
        plain[0] * HDR_REFERENCE_WHITE_NITS,
        plain[1] * HDR_REFERENCE_WHITE_NITS,
        plain[2] * HDR_REFERENCE_WHITE_NITS,
        transfer,
      )
    val expected = FloatArray(CHANNELS) { moved[it] / HDR_REFERENCE_WHITE_NITS }

    withClue("${spec.id} asks for ${expected.toList()} from a plain ${plain.toList()}, which is inside the tolerance") {
      (expected.indices.sumOf { abs(expected[it] - plain[it]).toDouble() } > CHANNELS * LIGHT_DRIFT) shouldBe true
    }
    expected.indices.forEach { channel ->
      withClue(
        "${spec.id} on $transfer drew ${drawn.toList()} and the reading asks for ${expected.toList()} " +
          "from ${plain.toList()}",
      ) {
        drawn[channel] shouldBe (expected[channel] plusOrMinus maxOf(expected[channel], 1f) * LIGHT_DRIFT)
      }
    }
  }

  /**
   * Runs [spec]'s step over a flat frame of colored HLG codes and checks every channel landed where [transformHlgCodes]
   * of those codes says.
   *
   * The frame goes in and comes out as HLG codes, so nothing here reads Core Image's own decode to light.
   */
  private fun assertDrawsOnHlgCodes(
    spec: EffectSpec,
    context: CIContext,
  ) {
    val plain = readHlgCodes(hlgCodes(HLG_COLOR), context)
    val drawn =
      readHlgCodes(stepFor(spec, HdrTransfer.Hlg).apply(hlgCodes(HLG_COLOR), frameOn(HdrTransfer.Hlg)), context)

    val matrix = checkNotNull(colorMatrixOf(spec)) { "${spec.id} is not a color matrix" }
    val expected = matrix.transformHlgCodes(plain[0], plain[1], plain[2])

    withClue("${spec.id} asks for ${expected.toList()} from a plain ${plain.toList()}, which is inside the tolerance") {
      (expected.indices.sumOf { abs(expected[it] - plain[it]).toDouble() } > CHANNELS * CODE_DRIFT) shouldBe true
    }
    expected.indices.forEach { channel ->
      withClue(
        "${spec.id} on HLG drew codes ${drawn.toList()} and the shared signal asks for ${expected.toList()} from " +
          "${plain.toList()}",
      ) {
        drawn[channel] shouldBe (expected[channel] plusOrMinus CODE_DRIFT)
      }
    }
  }

  private fun hlgCodes(codes: List<Float>): CIImage = flatIn(codes[0], codes[1], codes[2], kCGColorSpaceITUR_2100_HLG)

  private fun readHlgCodes(
    image: CIImage,
    context: CIContext,
  ): FloatArray = readLight(image, context, kCGColorSpaceITUR_2100_HLG)

  // Above white on red and green and below it on blue, all inside PQ's ceiling.
  private fun lit(): CIImage = light(LIT_RED, LIT_GREEN, LIT_BLUE)

  private fun light(
    red: Float,
    green: Float,
    blue: Float,
  ): CIImage = flatIn(red, green, blue, kCGColorSpaceExtendedLinearITUR_2020)

  private fun grey(
    signal: Float,
    spaceName: CFStringRef?,
  ): CIImage = flatIn(signal, signal, signal, spaceName)

  private fun frameOn(transfer: HdrTransfer): FrameInfo = FrameInfo(attributes(transfer), Duration.ZERO)

  private companion object {
    // A colored HLG pixel with each channel a long way from the others, above reference white on red.
    val HLG_COLOR = listOf(0.75f, 0.45f, 0.2f)

    // Red far enough up and blue far enough down that a harsh contrast takes them past the peak and below zero.
    val HLG_EXTREMES = listOf(0.9f, 0.6f, 0.1f)

    const val LIT_RED = 1.8f
    const val LIT_GREEN = 1.2f
    const val LIT_BLUE = 0.4f

    // What a half float working format leaves on a value, as a fraction of it.
    const val LIGHT_DRIFT = 0.01f
    const val WHITE_DRIFT = 0.005f

    // One ten bit code, what a half float working format and the curves Core Image interpolates leave on an HLG code.
    const val CODE_DRIFT = 1f / 1_023
  }
}

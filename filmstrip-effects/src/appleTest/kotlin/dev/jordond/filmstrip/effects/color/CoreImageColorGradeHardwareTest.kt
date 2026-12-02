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

  @Test
  fun `a saturation on an hlg grade mixes the shared signal of a colored pixel`() {
    val context = renderingContext()

    assertDrawsOnHlgCodes(Saturation(MUTED), context)
  }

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
    val HLG_COLOR = listOf(0.75f, 0.45f, 0.2f)

    val HLG_EXTREMES = listOf(0.9f, 0.6f, 0.1f)

    const val LIT_RED = 1.8f
    const val LIT_GREEN = 1.2f
    const val LIT_BLUE = 0.4f

    const val LIGHT_DRIFT = 0.01f
    const val WHITE_DRIFT = 0.005f

    const val CODE_DRIFT = 1f / 1_023
  }
}

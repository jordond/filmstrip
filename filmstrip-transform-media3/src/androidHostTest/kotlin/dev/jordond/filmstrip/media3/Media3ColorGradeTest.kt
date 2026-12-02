package dev.jordond.filmstrip.media3

import androidx.media3.effect.RgbMatrix
import dev.jordond.filmstrip.color.HDR_REFERENCE_WHITE_NITS
import dev.jordond.filmstrip.color.HLG_NOMINAL_PEAK_NITS
import dev.jordond.filmstrip.color.HLG_SYSTEM_GAMMA
import dev.jordond.filmstrip.color.SDR_DISPLAY_GAMMA
import dev.jordond.filmstrip.color.sdrSignalCeiling
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.Media3Handle
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.MEDIA3_HDR_PEAK_NITS
import dev.jordond.filmstrip.effects.color.Contrast
import dev.jordond.filmstrip.effects.color.HdrColorMatrixEffect
import dev.jordond.filmstrip.effects.color.Saturation
import dev.jordond.filmstrip.effects.color.colorMatrixOf
import dev.jordond.filmstrip.effects.color.toColumnMajor4x4
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What a color matrix lowers to on each of the two color spaces media3 works in.
 *
 * On SDR media3's own matrix multiplies the encoded signal the matrix is written against. A kept
 * grade reaches the shader as linear light, so the matrix travels in a pass of its own that moves
 * the light into that signal and back. Brightness alone keeps a lowering of its own on a grade,
 * covered by the device tests since building it calls into `android.opengl.Matrix`.
 */
class Media3ColorGradeTest {
  private val resolver = BuiltInEffectResolver()

  @Test
  fun `a color matrix runs through the hdr pass on an export that keeps its grade`() {
    val effect = hdrPassFor(Contrast(FACTOR), HdrTransfer.Pq)

    effect.transfer shouldBe HdrTransfer.Pq
    effect.matrix shouldBe colorMatrixOf(Contrast(FACTOR))
  }

  @Test
  fun `a color matrix resolves to media3's own matrix on an sdr export`() {
    val resolution = resolver.resolve(Contrast(FACTOR), capabilities(hdr = false), attributes(null))

    val handle = resolution.shouldBeInstanceOf<EffectResolution.Resolved>().effect.handle

    handle.shouldBeInstanceOf<Media3Handle.Video>().effect.shouldBeInstanceOf<RgbMatrix>()
  }

  @Test
  fun `the pass carries the matrix as the columns the shader multiplies by`() {
    val effect = hdrPassFor(Saturation(FACTOR), HdrTransfer.Hlg)

    effect.columns shouldBe checkNotNull(colorMatrixOf(Saturation(FACTOR))).toColumnMajor4x4()
  }

  // Every figure the shader reads comes off the shared constants, so a change to what reference
  // white or the display gamma means moves the pass with it rather than leaving a typed copy behind.
  @Test
  fun `a pq frame is read as display light against media3's peak`() {
    val uniforms = hdrPassFor(Contrast(FACTOR), HdrTransfer.Pq).uniforms

    uniforms.white shouldBe HDR_REFERENCE_WHITE_NITS / MEDIA3_HDR_PEAK_NITS
    uniforms.displayGamma shouldBe SDR_DISPLAY_GAMMA.toFloat()
    uniforms.ootfGamma shouldBe 1f
    uniforms.ceiling shouldBe HdrTransfer.Pq.sdrSignalCeiling
  }

  @Test
  fun `an hlg frame is read as scene light through the system gamma`() {
    val uniforms = hdrPassFor(Contrast(FACTOR), HdrTransfer.Hlg).uniforms

    uniforms.white shouldBe HDR_REFERENCE_WHITE_NITS / HLG_NOMINAL_PEAK_NITS
    uniforms.displayGamma shouldBe SDR_DISPLAY_GAMMA.toFloat()
    uniforms.ootfGamma shouldBe HLG_SYSTEM_GAMMA.toFloat()
    uniforms.ceiling shouldBe HdrTransfer.Hlg.sdrSignalCeiling
  }

  @Test
  fun `the two transfer functions do not read the frame the same way`() {
    val pq = hdrPassFor(Contrast(FACTOR), HdrTransfer.Pq).uniforms
    val hlg = hdrPassFor(Contrast(FACTOR), HdrTransfer.Hlg).uniforms

    hlg.ootfGamma shouldNotBe pq.ootfGamma
    hlg.ceiling shouldNotBe pq.ceiling
  }

  @Test
  fun `the pass compares by the matrix and the transfer it carries`() {
    val contrast = hdrPassFor(Contrast(FACTOR), HdrTransfer.Pq)

    contrast shouldBe hdrPassFor(Contrast(FACTOR), HdrTransfer.Pq)
    contrast shouldNotBe hdrPassFor(Contrast(FACTOR), HdrTransfer.Hlg)
    contrast shouldNotBe hdrPassFor(Saturation(FACTOR), HdrTransfer.Pq)
  }

  private fun hdrPassFor(
    spec: EffectSpec,
    transfer: HdrTransfer,
  ): HdrColorMatrixEffect {
    val resolution = resolver.resolve(spec, capabilities(hdr = true), attributes(transfer))

    val handle = resolution.shouldBeInstanceOf<EffectResolution.Resolved>().effect.handle

    return handle.shouldBeInstanceOf<Media3Handle.Video>().effect.shouldBeInstanceOf<HdrColorMatrixEffect>()
  }

  private fun attributes(transfer: HdrTransfer?) =
    Attributes(
      inputSize = FRAME,
      outputSize = FRAME,
      layoutSize = FRAME,
      colorSpace = if (transfer == null) ColorSpace.Bt709 else ColorSpace.Bt2020,
      hdrTransfer = transfer,
      frameRate = FrameRate.of(30),
      span = TimeRange.of(Duration.ZERO, 1.seconds),
      opaque = NormalizedRect.Full,
      previewClock = null,
      storedSize = FRAME,
    )

  private fun capabilities(hdr: Boolean) =
    RenderCapabilities(
      api = RenderApi.OpenGlEs,
      supportsFragmentShader = true,
      supportsComputeShader = false,
      supportsHdr = hdr,
      colorSpaces = setOf(ColorSpace.Bt709, ColorSpace.Bt2020),
      maxTextureSize = 8_192,
      features = emptySet(),
    )

  private companion object {
    val FRAME = Size(1280, 720)

    const val FACTOR = 0.5f
  }
}

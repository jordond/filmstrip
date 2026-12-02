package dev.jordond.filmstrip.media3.internal.fill

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.effects.color.HdrColorMatrixUniforms
import dev.jordond.filmstrip.effects.color.IDENTITY_GRADE_LIGHT_GLSL
import dev.jordond.filmstrip.effects.media3BlendLightGlsl
import dev.jordond.filmstrip.effects.media3SignalUniforms
import dev.jordond.filmstrip.effects.spatial.SpatialBlur
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.PlacedFrame
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.backgroundGain
import dev.jordond.filmstrip.transform.internal.geometry.blurPlan
import dev.jordond.filmstrip.transform.internal.geometry.coverScale
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import java.util.concurrent.Executor

internal class FillCoverBlur(
  private val fill: Fill.Blurred,
  private val outputSize: Size,
  private val rect: NormalizedRect,
  private val transfer: HdrTransfer? = null,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram {
    val domain =
      when {
        !useHdr -> null
        transfer != null -> transfer.media3SignalUniforms
        else -> throw VideoFrameProcessingException(
          "A blurred fill keeps no grade, and this frame processor runs in HDR.",
        )
      }
    val blendLight = media3BlendLightGlsl(transfer.takeIf { useHdr })
    return FillCoverBlurShaderProgram(useHdr, fill, outputSize, rect.inWholePixelsOf(outputSize), domain, blendLight)
  }

  override fun equals(other: Any?): Boolean =
    this === other || (
      other is FillCoverBlur &&
        fill == other.fill &&
        outputSize == other.outputSize &&
        rect == other.rect &&
        transfer == other.transfer
    )

  override fun hashCode(): Int =
    HASH * (HASH * (HASH * fill.hashCode() + outputSize.hashCode()) + rect.hashCode()) + transfer.hashCode()

  private companion object {
    const val HASH = 31
  }
}

private class FillCoverBlurShaderProgram(
  private val useHdr: Boolean,
  fill: Fill.Blurred,
  private val outputSize: Size,
  sharp: PixelRect,
  private val domain: HdrColorMatrixUniforms?,
  blendLight: String,
) : GlShaderProgram {
  private var inputListener: GlShaderProgram.InputListener = object : GlShaderProgram.InputListener {}
  private var outputListener: GlShaderProgram.OutputListener = object : GlShaderProgram.OutputListener {}
  private var errorListener = GlShaderProgram.ErrorListener {}
  private var errorListenerExecutor: Executor = Executor { it.run() }

  private val plan = fill.blurPlan(outputSize)
  private val smallWidth = plan.width
  private val smallHeight = plan.heightOf(outputSize.height)
  private val across = SpatialBlur.gaussianUniforms(plan, outputSize.height, horizontal = true)
  private val upward = SpatialBlur.gaussianUniforms(plan, outputSize.height, horizontal = false)
  private val gain = fill.backgroundGain
  private val signal = SpatialBlur.signalUniforms(domain)
  private val signalGlsl =
    SpatialBlur.signalGlsl(IDENTITY_GRADE_LIGHT_GLSL).takeIf { domain != null } ?: IDENTITY_SIGNAL_GLSL

  private val coverProgram = program(VERTEX_SHADER, COVER_FRAGMENT_SHADER)
  private val downProgram = program(STEP_VERTEX_SHADER, boxDownFragmentShader(signalGlsl))
  private val blurProgram = program(STEP_VERTEX_SHADER, SpatialBlur.GAUSSIAN_GLSL)
  private val compositeProgram = program(STEP_VERTEX_SHADER, compositeFragmentShader(signalGlsl, blendLight))

  private var coverTexture = GlTextureInfo.UNSET
  private var downTexture = GlTextureInfo.UNSET
  private var acrossTexture = GlTextureInfo.UNSET
  private var outputTexture = GlTextureInfo.UNSET

  private var lastInputSize: Size? = null
  private var coverScaleUniform = floatArrayOf(1f, 1f)
  private var coverOffsetUniform = floatArrayOf(0f, 0f)

  private val sharpMinUniform =
    floatArrayOf(sharp.left / outputSize.width.toFloat(), 1f - sharp.bottom / outputSize.height.toFloat())
  private val sharpMaxUniform =
    floatArrayOf(sharp.right / outputSize.width.toFloat(), 1f - sharp.top / outputSize.height.toFloat())
  private var outputTextureInUse = false

  override fun setInputListener(inputListener: GlShaderProgram.InputListener) {
    this.inputListener = inputListener
    if (!outputTextureInUse) inputListener.onReadyToAcceptInputFrame()
  }

  override fun setOutputListener(outputListener: GlShaderProgram.OutputListener) {
    this.outputListener = outputListener
  }

  override fun setErrorListener(
    executor: Executor,
    errorListener: GlShaderProgram.ErrorListener,
  ) {
    this.errorListenerExecutor = executor
    this.errorListener = errorListener
  }

  override fun queueInputFrame(
    glObjectsProvider: GlObjectsProvider,
    inputTexture: GlTextureInfo,
    presentationTimeUs: Long,
  ) {
    check(!outputTextureInUse) { "Release the prior output frame before queuing another." }
    try {
      ensureConfigured(glObjectsProvider, inputTexture.width, inputTexture.height)
      outputTextureInUse = true

      drawCover(inputTexture)
      drawBoxDown()
      drawBlur(downTexture, acrossTexture, across)
      drawBlur(acrossTexture, downTexture, upward)
      drawComposite(inputTexture)

      inputListener.onInputFrameProcessed(inputTexture)
      outputListener.onOutputFrameAvailable(outputTexture, presentationTimeUs)
    } catch (e: GlUtil.GlException) {
      errorListenerExecutor.execute {
        errorListener.onError(VideoFrameProcessingException.from(e, presentationTimeUs))
      }
    }
  }

  override fun releaseOutputFrame(outputTexture: GlTextureInfo) {
    outputTextureInUse = false
    inputListener.onReadyToAcceptInputFrame()
  }

  override fun signalEndOfCurrentInputStream() {
    outputListener.onCurrentOutputStreamEnded()
  }

  override fun flush() {
    outputTextureInUse = false
    inputListener.onFlush()
    inputListener.onReadyToAcceptInputFrame()
  }

  override fun release() {
    try {
      listOf(coverTexture, downTexture, acrossTexture, outputTexture).forEach { it.release() }
      listOf(coverProgram, downProgram, blurProgram, compositeProgram).forEach { it.delete() }
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }
  }

  private fun ensureConfigured(
    glObjectsProvider: GlObjectsProvider,
    inputWidth: Int,
    inputHeight: Int,
  ) {
    if (coverTexture == GlTextureInfo.UNSET) {
      coverTexture = allocateTexture(glObjectsProvider, outputSize.width, outputSize.height)
      downTexture = allocateTexture(glObjectsProvider, smallWidth, smallHeight)
      acrossTexture = allocateTexture(glObjectsProvider, smallWidth, smallHeight)
      outputTexture = allocateTexture(glObjectsProvider, outputSize.width, outputSize.height)
    }

    val inputSize = Size(inputWidth, inputHeight)
    if (inputSize == lastInputSize) return
    lastInputSize = inputSize

    val cover = coverScale(inputSize, outputSize)
    val coverWidthFraction = outputSize.width / (cover * inputSize.width)
    val coverHeightFraction = outputSize.height / (cover * inputSize.height)
    coverScaleUniform = floatArrayOf(coverWidthFraction, coverHeightFraction)
    coverOffsetUniform = floatArrayOf((1f - coverWidthFraction) / 2f, (1f - coverHeightFraction) / 2f)
  }

  private fun drawCover(inputTexture: GlTextureInfo) {
    focus(coverTexture)
    coverProgram.use()
    coverProgram.setSamplerTexIdUniform("uTexSampler", inputTexture.texId, 0)
    coverProgram.setFloatsUniform("uCoverScale", coverScaleUniform)
    coverProgram.setFloatsUniform("uCoverOffset", coverOffsetUniform)
    draw(coverProgram)
  }

  private fun drawBoxDown() {
    focus(downTexture)
    downProgram.use()
    downProgram.setSamplerTexIdUniform(FRAME, coverTexture.texId, 0)
    downProgram.setFloatsUniform("uTargetSize", floatArrayOf(smallWidth.toFloat(), smallHeight.toFloat()))
    downProgram.setFloatsUniform("uBox", floatArrayOf(plan.factor.toFloat()))
    if (domain != null) signal.forEach { (name, value) -> downProgram.setFloatsUniform(name, value) }
    draw(downProgram)
  }

  private fun drawBlur(
    from: GlTextureInfo,
    into: GlTextureInfo,
    uniforms: Map<String, FloatArray>,
  ) {
    focus(into)
    blurProgram.use()
    blurProgram.setSamplerTexIdUniform(FRAME, from.texId, 0)
    val (arrays, values) = uniforms.entries.partition { (name, _) -> name.endsWith("[0]") }
    values.forEach { (name, value) -> blurProgram.setFloatsUniform(name, value) }
    blurProgram.bindAttributesAndUniforms()
    arrays.forEach { (name, value) -> GLES20.glUniform1fv(blurProgram.getUniformLocation(name), value.size, value, 0) }
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    GlUtil.checkGlError()
  }

  private fun drawComposite(inputTexture: GlTextureInfo) {
    focus(outputTexture)
    compositeProgram.use()
    compositeProgram.setSamplerTexIdUniform(FRAME, downTexture.texId, 0)
    compositeProgram.setSamplerTexIdUniform("uSharpSampler", inputTexture.texId, 1)
    compositeProgram.setFloatsUniform("uSharpMin", sharpMinUniform)
    compositeProgram.setFloatsUniform("uSharpMax", sharpMaxUniform)
    compositeProgram.setFloatsUniform("uGain", floatArrayOf(gain))
    if (domain != null) signal.forEach { (name, value) -> compositeProgram.setFloatsUniform(name, value) }
    draw(compositeProgram)
  }

  private fun focus(texture: GlTextureInfo) {
    GlUtil.focusFramebufferUsingCurrentContext(texture.fboId, texture.width, texture.height)
    GlUtil.clearFocusedBuffers()
  }

  private fun draw(program: GlProgram) {
    program.bindAttributesAndUniforms()
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    GlUtil.checkGlError()
  }

  private fun allocateTexture(
    glObjectsProvider: GlObjectsProvider,
    width: Int,
    height: Int,
  ): GlTextureInfo {
    val texId = GlUtil.createTexture(width, height, useHdr)
    return glObjectsProvider.createBuffersForTexture(texId, width, height)
  }

  private fun program(
    vertex: String,
    fragment: String,
  ): GlProgram =
    try {
      GlProgram(vertex, fragment).apply {
        setBufferAttribute(
          "aFramePosition",
          GlUtil.getNormalizedCoordinateBounds(),
          GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
        )
      }
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }
}

private const val FRAME = "uFrame"
private const val QUAD_VERTICES = 4

private const val IDENTITY_SIGNAL_GLSL =
  """
  vec3 toSignal(vec3 light) { return light; }
  vec3 fromSignal(vec3 signal) { return signal; }
  """

private val VERTEX_SHADER =
  """
  #version 100
  attribute vec4 aFramePosition;
  varying vec2 vTexSamplingCoord;
  void main() {
    gl_Position = aFramePosition;
    vTexSamplingCoord = aFramePosition.xy * 0.5 + 0.5;
  }
  """.trimIndent()

private val COVER_FRAGMENT_SHADER =
  """
  #version 100
  precision highp float;
  uniform sampler2D uTexSampler;
  uniform vec2 uCoverScale;
  uniform vec2 uCoverOffset;
  varying vec2 vTexSamplingCoord;
  void main() {
    vec2 uv = vTexSamplingCoord * uCoverScale + uCoverOffset;
    gl_FragColor = texture2D(uTexSampler, uv);
  }
  """.trimIndent()

private val STEP_VERTEX_SHADER =
  """
  #version 300 es
  in vec4 aFramePosition;
  out vec2 vUv;
  void main() {
    gl_Position = aFramePosition;
    vUv = aFramePosition.xy * 0.5 + 0.5;
  }
  """.trimIndent()

private fun boxDownFragmentShader(signalGlsl: String): String =
  """
  #version 300 es
  precision highp float;
  in vec2 vUv;
  out vec4 fragColor;
  uniform sampler2D $FRAME;
  uniform vec2 uTargetSize;
  uniform float uBox;
  $signalGlsl

  vec4 premultipliedAt(ivec2 texel, ivec2 size) {
    vec4 read = texelFetch($FRAME, clamp(texel, ivec2(0), size - 1), 0);
    return vec4(toSignal(read.rgb) * read.a, read.a);
  }

${SpatialBlur.BOX_DOWN_GLSL.prependIndent("  ")}

  void main() {
    fragColor = boxedDown(textureSize($FRAME, 0), vUv, uTargetSize, uBox);
  }
  """.trimIndent()

private fun compositeFragmentShader(
  signalGlsl: String,
  blendLight: String,
): String =
  """
  #version 300 es
  precision highp float;
  in vec2 vUv;
  out vec4 fragColor;
  uniform sampler2D $FRAME;
  uniform sampler2D uSharpSampler;
  uniform vec2 uSharpMin;
  uniform vec2 uSharpMax;
  uniform float uGain;
  $signalGlsl
  $blendLight

  void main() {
    vec4 background = textureLod($FRAME, vUv, 0.0);
    vec3 straight = background.a > 0.0 ? background.rgb / background.a : vec3(0.0);
    vec3 cover = fromSignal(straight * uGain);
    if (vUv.x >= uSharpMin.x && vUv.x < uSharpMax.x && vUv.y >= uSharpMin.y && vUv.y < uSharpMax.y) {
      vec4 sharp = texture(uSharpSampler, (vUv - uSharpMin) / (uSharpMax - uSharpMin));
      fragColor = vec4(fromBlendLight(mix(toBlendLight(cover), toBlendLight(sharp.rgb), sharp.a)), 1.0);
    } else {
      fragColor = vec4(cover, 1.0);
    }
  }
  """.trimIndent()

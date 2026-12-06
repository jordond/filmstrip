package androidx.media3.effect

import android.opengl.GLES20
import androidx.media3.common.ColorInfo
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.FRAME_VERTEX_SHADER
import dev.jordond.filmstrip.media3.internal.route.EIGHT_BIT_CODES
import dev.jordond.filmstrip.media3.internal.route.LOWER_LANE
import dev.jordond.filmstrip.media3.internal.route.LaneDraw
import dev.jordond.filmstrip.media3.internal.route.LaneDrawMode
import dev.jordond.filmstrip.media3.internal.route.UPPER_LANE
import dev.jordond.filmstrip.media3.internal.route.dissolvedCodes
import dev.jordond.filmstrip.media3.internal.route.laneDrawAt
import dev.jordond.filmstrip.media3.internal.route.laneLightMixGlsl
import java.nio.ByteBuffer

internal val laneCompositors: GlTextureFrameCompositor.Factory =
  GlTextureFrameCompositor.Factory { objects, working, errors, executor, downstream ->
    DefaultGlTextureFrameCompositor
      .Factory { LaneCompositorProgram(FrameProcessorUtils.useHighPrecisionColorComponents(working)) }
      .create(objects, working, errors, executor, downstream)
  }

internal class LaneCompositorProgram(
  highPrecision: Boolean,
) : GlTextureFrameCompositor.CompositorGlProgram {
  private val drawer = LaneMixDrawer(highPrecision)

  override fun drawFrame(
    framesToComposite: List<GlTextureFrame>,
    outputTexture: GlTextureInfo,
  ) {
    val first = framesToComposite.first()
    val settings = first.metadata[DefaultGlFrameProcessor.KEY_COMPOSITOR_SETTINGS] as? VideoCompositorSettings
    val lanes = framesToComposite.associateBy { it.metadata[DefaultGlFrameProcessor.KEY_COMPOSITION_SEQUENCE_INDEX] }
    val upper = (lanes[UPPER_LANE] ?: first).glTextureInfo
    val lower = (lanes[LOWER_LANE] ?: lanes[UPPER_LANE] ?: first).glTextureInfo
    val draw = settings.laneDrawAt(first.presentationTimeUs, outputTexture.width, outputTexture.height)

    GlUtil.focusFramebufferUsingCurrentContext(outputTexture.fboId, outputTexture.width, outputTexture.height)
    GlUtil.clearFocusedBuffers()
    drawer.draw(upper.texId, lower.texId, draw, outputTexture.width, outputTexture.height)
  }

  override fun release() {
    drawer.release()
  }
}

internal class LaneMixDrawer(
  private val highPrecision: Boolean,
) {
  private val programs = HashMap<HdrTransfer?, GlProgram>()
  private val codes = IntArray(1)
  private var codesProgress = Double.NaN

  fun draw(
    upper: Int,
    lower: Int,
    draw: LaneDraw,
    width: Int,
    height: Int,
  ) {
    val program = programFor(draw.transfer.takeIf { highPrecision })
    GLES20.glDisable(GLES20.GL_BLEND)
    program.use()
    program.setSamplerTexIdUniform("uUpper", upper, UPPER_UNIT)
    program.setSamplerTexIdUniform("uLower", lower, LOWER_UNIT)
    if (draw.mode == LaneDrawMode.Dissolve && !highPrecision) {
      program.setSamplerTexIdUniform("uCodes", codesTexture(draw.progress), CODES_UNIT)
    } else {
      program.setSamplerTexIdUniform("uCodes", upper, CODES_UNIT)
    }
    program.write(draw, width, height)
    program.bindAttributesAndUniforms()
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    GlUtil.checkGlError()
  }

  fun release() {
    try {
      programs.values.forEach(GlProgram::delete)
      if (codes[0] != 0) GlUtil.deleteTexture(codes[0])
    } catch (failure: GlUtil.GlException) {
      throw VideoFrameProcessingException.from(failure)
    } finally {
      programs.clear()
      codes[0] = 0
    }
  }

  private fun programFor(transfer: HdrTransfer?): GlProgram =
    programs.getOrPut(transfer) {
      GlProgram(FRAME_VERTEX_SHADER, laneMixShader(laneLightMixGlsl(transfer))).apply {
        setInternalTexturesRequireNearestSampling(true)
        setBufferAttribute(
          "aFramePosition",
          GlUtil.getNormalizedCoordinateBounds(),
          GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
        )
      }
    }

  private fun codesTexture(progress: Double): Int {
    if (codes[0] == 0) {
      GLES20.glGenTextures(1, codes, 0)
      GlUtil.bindTexture(GLES20.GL_TEXTURE_2D, codes[0], GLES20.GL_NEAREST)
    }
    if (progress != codesProgress) {
      GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, codes[0])
      GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
      GLES20.glTexImage2D(
        GLES20.GL_TEXTURE_2D,
        0,
        GLES20.GL_LUMINANCE,
        EIGHT_BIT_CODES,
        EIGHT_BIT_CODES,
        0,
        GLES20.GL_LUMINANCE,
        GLES20.GL_UNSIGNED_BYTE,
        ByteBuffer.wrap(dissolvedCodes(progress)),
      )
      codesProgress = progress
    }
    return codes[0]
  }

  private fun GlProgram.write(
    draw: LaneDraw,
    width: Int,
    height: Int,
  ) {
    val geometry = draw.geometry
    setFloatsUniform("uSize", floatArrayOf(width.toFloat(), height.toFloat()))
    setFloatUniform("uMode", draw.mode.ordinal.toFloat())
    setFloatUniform("uShowUpper", if (draw.shownLane == UPPER_LANE) 1f else 0f)
    setFloatUniform("uIncomingUpper", if (draw.incomingLane == UPPER_LANE) 1f else 0f)
    setFloatUniform("uProgress", draw.progress.toFloat())
    setFloatUniform("uByCodes", if (highPrecision) 0f else 1f)
    setFloatUniform("uVertical", if (geometry?.vertical == true) 1f else 0f)
    setFloatUniform("uReversed", if (geometry?.reversed == true) 1f else 0f)
    setFloatUniform("uExtent", (geometry?.extentPx ?: width).toFloat())
    setFloatUniform("uEdge", (geometry?.edgePx ?: 0).toFloat())
  }

  private companion object {
    const val UPPER_UNIT = 0
    const val LOWER_UNIT = 1
    const val CODES_UNIT = 2
    const val QUAD_VERTICES = 4
  }
}

internal fun laneMixShader(lightMix: String): String =
  """
  #version 100
  precision highp float;
  uniform sampler2D uUpper;
  uniform sampler2D uLower;
  uniform sampler2D uCodes;
  uniform vec2 uSize;
  uniform float uMode;
  uniform float uShowUpper;
  uniform float uIncomingUpper;
  uniform float uProgress;
  uniform float uByCodes;
  uniform float uVertical;
  uniform float uReversed;
  uniform float uExtent;
  uniform float uEdge;
  varying vec2 vTexSamplingCoord;
  $lightMix
  vec4 texel(sampler2D lane, vec2 pixel) {
    return texture2D(lane, (pixel + 0.5) / uSize);
  }
  vec4 incomingAt(vec2 pixel) {
    return uIncomingUpper > 0.5 ? texel(uUpper, pixel) : texel(uLower, pixel);
  }
  vec4 outgoingAt(vec2 pixel) {
    return uIncomingUpper > 0.5 ? texel(uLower, pixel) : texel(uUpper, pixel);
  }
  float codeOf(float from, float to) {
    vec2 at = (floor(vec2(to, from) * 255.0 + 0.5) + 0.5) / ${EIGHT_BIT_CODES}.0;
    return texture2D(uCodes, at).r;
  }
  vec2 pixelAt(float d, vec2 pixel) {
    float along = clamp(uReversed > 0.5 ? uExtent - 1.0 - d : d, 0.0, uExtent - 1.0);
    return uVertical > 0.5 ? vec2(pixel.x, uSize.y - 1.0 - along) : vec2(along, pixel.y);
  }
  void main() {
    vec2 pixel = floor(vTexSamplingCoord * uSize);
    if (uMode < 0.5) {
      gl_FragColor = uShowUpper > 0.5 ? texel(uUpper, pixel) : texel(uLower, pixel);
      return;
    }
    if (uMode < 1.5) {
      vec4 from = outgoingAt(pixel);
      vec4 to = incomingAt(pixel);
      if (uByCodes > 0.5) {
        gl_FragColor = vec4(codeOf(from.r, to.r), codeOf(from.g, to.g), codeOf(from.b, to.b), 1.0);
      } else {
        gl_FragColor = vec4(mixInLight(from.rgb, to.rgb, uProgress), 1.0);
      }
      return;
    }
    float row = uSize.y - 1.0 - pixel.y;
    float along = uVertical > 0.5 ? row : pixel.x;
    float d = uReversed > 0.5 ? uExtent - 1.0 - along : along;
    if (d < uEdge) {
      float shift = uMode > 2.5 ? uExtent - uEdge : 0.0;
      gl_FragColor = incomingAt(pixelAt(d + shift, pixel));
    } else {
      float away = uMode > 3.5 ? uEdge : 0.0;
      gl_FragColor = outgoingAt(pixelAt(d - away, pixel));
    }
  }
  """.trimIndent()

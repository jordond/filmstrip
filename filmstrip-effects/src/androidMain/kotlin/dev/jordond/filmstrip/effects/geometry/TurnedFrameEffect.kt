package dev.jordond.filmstrip.effects.geometry

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.geometry.Size as FrameSize

internal class TurnedFrameEffect(
  val rotate: Rotate,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram =
    try {
      TurnedFrameShaderProgram(rotate, useHdr)
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }

  override fun equals(other: Any?): Boolean = this === other || (other is TurnedFrameEffect && rotate == other.rotate)

  override fun hashCode(): Int = rotate.hashCode()
}

private class TurnedFrameShaderProgram(
  private val rotate: Rotate,
  useHdr: Boolean,
) : BaseGlShaderProgram(useHdr, TEXTURE_POOL_CAPACITY) {
  private val program =
    GlProgram(VERTEX_SHADER, FRAGMENT_SHADER).apply {
      setBufferAttribute(
        "aFramePosition",
        GlUtil.getNormalizedCoordinateBounds(),
        GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
      )
    }
  private var input = FrameSize(1, 1)

  override fun configure(
    inputWidth: Int,
    inputHeight: Int,
  ): Size {
    input = FrameSize(inputWidth, inputHeight)
    val turned = rotate.turnedFrame(input)
    return Size(turned.width, turned.height)
  }

  override fun drawFrame(
    inputTexId: Int,
    presentationTimeUs: Long,
  ) {
    try {
      val matrix = rotate.frameToSource(input)
      program.use()
      program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
      program.setFloatsUniform("uU", floatArrayOf(matrix[0], matrix[3], matrix[6]))
      program.setFloatsUniform("uV", floatArrayOf(matrix[1], matrix[4], matrix[7]))
      program.bindAttributesAndUniforms()
      GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
      GlUtil.checkGlError()
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException.from(e, presentationTimeUs)
    }
  }

  override fun release() {
    super.release()
    try {
      program.delete()
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }
  }
}

private const val TEXTURE_POOL_CAPACITY = 1
private const val QUAD_VERTICES = 4

private val VERTEX_SHADER =
  """
  #version 300 es
  in vec4 aFramePosition;
  out vec2 vUv;
  void main() {
    gl_Position = aFramePosition;
    vUv = aFramePosition.xy * 0.5 + 0.5;
  }
  """.trimIndent()

private val FRAGMENT_SHADER =
  """
  #version 300 es
  precision highp float;
  uniform sampler2D uTexSampler;
  uniform vec3 uU;
  uniform vec3 uV;
  in vec2 vUv;
  out vec4 outColor;
  void main() {
    vec3 at = vec3(vUv, 1.0);
    vec2 source = vec2(dot(uU, at), dot(uV, at));
    if (any(lessThan(source, vec2(0.0))) || any(greaterThan(source, vec2(1.0)))) {
      outColor = vec4(0.0, 0.0, 0.0, 1.0);
      return;
    }
    outColor = texture(uTexSampler, source);
  }
  """.trimIndent()

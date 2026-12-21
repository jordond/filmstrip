package dev.jordond.filmstrip.media3.internal

import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram

internal class FullFramePass(
  useHdr: Boolean,
  fragmentShader: String,
  private val samplesInput: Boolean = true,
  private val beforeDraw: GlProgram.(Long) -> Unit = {},
  private val beforeSizedDraw: GlProgram.(Long, Int, Int) -> Unit = { _, _, _ -> },
  uniforms: GlProgram.() -> Unit = {},
) : BaseGlShaderProgram(useHdr, 1) {
  private val glProgram =
    try {
      GlProgram(FRAME_VERTEX_SHADER, fragmentShader)
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }

  init {
    glProgram.setBufferAttribute(
      "aFramePosition",
      GlUtil.getNormalizedCoordinateBounds(),
      GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
    )
    glProgram.uniforms()
  }

  private var frameWidth = 0
  private var frameHeight = 0

  override fun configure(
    inputWidth: Int,
    inputHeight: Int,
  ): Size {
    frameWidth = inputWidth
    frameHeight = inputHeight
    return Size(inputWidth, inputHeight)
  }

  override fun drawFrame(
    inputTexId: Int,
    presentationTimeUs: Long,
  ) {
    try {
      glProgram.use()
      glProgram.beforeDraw(presentationTimeUs)
      glProgram.beforeSizedDraw(presentationTimeUs, frameWidth, frameHeight)
      if (samplesInput) glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
      glProgram.bindAttributesAndUniforms()
      GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e, presentationTimeUs)
    }
  }

  override fun release() {
    super.release()
    try {
      glProgram.delete()
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }
  }
}

internal val FRAME_VERTEX_SHADER =
  """
  #version 100
  attribute vec4 aFramePosition;
  varying vec2 vTexSamplingCoord;
  void main() {
    gl_Position = aFramePosition;
    vTexSamplingCoord = aFramePosition.xy * 0.5 + 0.5;
  }
  """.trimIndent()

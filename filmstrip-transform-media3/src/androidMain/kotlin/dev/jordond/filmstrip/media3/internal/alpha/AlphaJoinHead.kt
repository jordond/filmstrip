package dev.jordond.filmstrip.media3.internal.alpha

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.media3.internal.FRAME_VERTEX_SHADER
import java.nio.ByteBuffer

@UnstableApi
internal class AlphaJoinHead(
  private val sourceTimeOf: (compositionUs: Long) -> Long,
  private val openPlanes: (Context) -> AlphaPlaneSource,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = AlphaJoinProgram(useHdr, { openPlanes(context) }, sourceTimeOf)
}

@UnstableApi
internal class AlphaJoinProgram(
  useHdr: Boolean,
  private val openPlanes: () -> AlphaPlaneSource,
  private val sourceTimeOf: (Long) -> Long,
) : BaseGlShaderProgram(useHdr, 1) {
  private val glProgram =
    try {
      GlProgram(FRAME_VERTEX_SHADER, FRAGMENT_SHADER)
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }
  private val alphaTexture: Int
  private var planes: AlphaPlaneSource? = null
  private var uploadedUs = Long.MIN_VALUE
  private var frameWidth = 0
  private var frameHeight = 0

  init {
    glProgram.setBufferAttribute(
      "aFramePosition",
      GlUtil.getNormalizedCoordinateBounds(),
      GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
    )
    val ids = IntArray(1)
    GLES20.glGenTextures(1, ids, 0)
    alphaTexture = ids[0]
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, alphaTexture)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
  }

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
      val source = planes ?: openPlanes().also { planes = it }
      val plane = source.planeAt(sourceTimeOf(presentationTimeUs))
      if (plane.timeUs != uploadedUs) upload(plane)
      glProgram.use()
      glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
      glProgram.setSamplerTexIdUniform("uAlphaSampler", alphaTexture, 1)
      glProgram.bindAttributesAndUniforms()
      GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e, presentationTimeUs)
    }
  }

  override fun release() {
    super.release()
    planes?.close()
    try {
      glProgram.delete()
      GLES20.glDeleteTextures(1, intArrayOf(alphaTexture), 0)
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }
  }

  private fun upload(plane: AlphaPlane) {
    val upright = ByteBuffer.allocateDirect(plane.codes.size)
    for (row in plane.height - 1 downTo 0) upright.put(plane.codes, row * plane.width, plane.width)
    upright.rewind()
    GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, alphaTexture)
    GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
    GLES20.glTexImage2D(
      GLES20.GL_TEXTURE_2D,
      0,
      GLES20.GL_LUMINANCE,
      plane.width,
      plane.height,
      0,
      GLES20.GL_LUMINANCE,
      GLES20.GL_UNSIGNED_BYTE,
      upright,
    )
    GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, DEFAULT_UNPACK_ALIGNMENT)
    GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    uploadedUs = plane.timeUs
  }
}

private const val DEFAULT_UNPACK_ALIGNMENT = 4

private val FRAGMENT_SHADER =
  """
  #version 100
  precision highp float;
  uniform sampler2D uTexSampler;
  uniform sampler2D uAlphaSampler;
  varying vec2 vTexSamplingCoord;
  void main() {
    vec4 frame = texture2D(uTexSampler, vTexSamplingCoord);
    float alpha = texture2D(uAlphaSampler, vTexSamplingCoord).r;
    gl_FragColor = vec4(frame.rgb, alpha);
  }
  """.trimIndent()

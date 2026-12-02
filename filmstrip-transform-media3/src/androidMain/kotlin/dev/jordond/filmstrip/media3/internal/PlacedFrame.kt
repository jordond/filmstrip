package dev.jordond.filmstrip.media3.internal

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.geometry.CanvasPlacement
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import androidx.media3.common.util.Size as Media3Size

internal data class PlacedFrame(
  val rect: NormalizedRect,
  val size: Size,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = PlacedFrameProgram(useHdr, this)

  override fun isNoOp(
    inputWidth: Int,
    inputHeight: Int,
  ): Boolean =
    size == Size(inputWidth, inputHeight) && rect.inWholePixelsOf(size) == PixelRect(0, 0, size.width, size.height)

  companion object {
    fun canvasOf(canvas: CanvasPlacement): PlacedFrame = PlacedFrame(canvas.contentInCanvas, canvas.size)
  }
}

private class PlacedFrameProgram(
  useHdr: Boolean,
  private val placed: PlacedFrame,
) : BaseGlShaderProgram(useHdr, 1) {
  private val glProgram =
    try {
      GlProgram(FRAME_VERTEX_SHADER, FRAGMENT_SHADER)
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }

  init {
    glProgram.setBufferAttribute(
      "aFramePosition",
      GlUtil.getNormalizedCoordinateBounds(),
      GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
    )
  }

  override fun configure(
    inputWidth: Int,
    inputHeight: Int,
  ): Media3Size {
    val output = placed.size
    val pixels = placed.rect.inWholePixelsOf(output)
    val width = output.width.toFloat()
    val height = output.height.toFloat()
    glProgram.setFloatsUniform("uRectMin", floatArrayOf(pixels.left / width, 1f - pixels.bottom / height))
    glProgram.setFloatsUniform("uRectMax", floatArrayOf(pixels.right / width, 1f - pixels.top / height))
    return Media3Size(output.width, output.height)
  }

  override fun drawFrame(
    inputTexId: Int,
    presentationTimeUs: Long,
  ) {
    try {
      glProgram.use()
      glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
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

private val FRAGMENT_SHADER =
  """
  #version 100
  precision highp float;
  uniform sampler2D uTexSampler;
  uniform vec2 uRectMin;
  uniform vec2 uRectMax;
  varying vec2 vTexSamplingCoord;
  void main() {
    vec2 at = vTexSamplingCoord;
    if (all(greaterThanEqual(at, uRectMin)) && all(lessThan(at, uRectMax))) {
      gl_FragColor = texture2D(uTexSampler, (at - uRectMin) / (uRectMax - uRectMin));
    } else {
      gl_FragColor = vec4(0.0);
    }
  }
  """.trimIndent()

package dev.jordond.filmstrip.effects.filters.tape

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.PreviewClock
import dev.jordond.filmstrip.effects.filters.internal.FULL_FRAME_VERTEX_SHADER
import dev.jordond.filmstrip.effects.filters.internal.requireGles3

internal class TapePictureEffect(
  private val look: TapeLook,
  private val span: TimeRange,
  private val previewClock: PreviewClock? = null,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram {
    if (useHdr) {
      throw VideoFrameProcessingException(
        "${look.id.value} requires SDR, and this frame processor runs in HDR.",
      )
    }
    try {
      requireGles3(look.id.value, GlUtil.getContextMajorVersion())
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }
    return TapePictureShaderProgram(look, span, previewClock)
  }

  override fun equals(other: Any?): Boolean =
    this === other ||
      (other is TapePictureEffect && look == other.look && span == other.span && previewClock === other.previewClock)

  override fun hashCode(): Int = 31 * look.hashCode() + span.hashCode()
}

internal class TapePictureShaderProgram(
  private val look: TapeLook,
  private val span: TimeRange,
  private val previewClock: PreviewClock? = null,
) : BaseGlShaderProgram(false, TEXTURE_POOL_CAPACITY) {
  private var width = 1
  private var height = 1

  private val program =
    try {
      GlProgram(FULL_FRAME_VERTEX_SHADER, TapePictureShader.FRAGMENT).apply {
        setBufferAttribute(
          "aFramePosition",
          GlUtil.getNormalizedCoordinateBounds(),
          GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
        )
      }
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }

  override fun configure(
    inputWidth: Int,
    inputHeight: Int,
  ): Size {
    width = inputWidth
    height = inputHeight
    return Size(inputWidth, inputHeight)
  }

  override fun drawFrame(
    inputTexId: Int,
    presentationTimeUs: Long,
  ) {
    try {
      program.use()
      program.setSamplerTexIdUniform(TapePictureShader.TEXTURE, inputTexId, 0)
      program.setFloatsUniform(TapePictureShader.RESOLUTION, floatArrayOf(width.toFloat(), height.toFloat()))
      program.setFloatUniform(TapePictureShader.FLIP_V, 1f)
      val frame = TapePictureFrame.of(look, presentationTimeUs / MICROS_PER_SECOND, span, previewClock)
      TapePictureShader.uniforms(look, frame).forEach { (name, value) ->
        program.setFloatUniform(name, value)
      }
      program.bindAttributesAndUniforms()
      GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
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

  private companion object {
    const val TEXTURE_POOL_CAPACITY = 1
    const val MICROS_PER_SECOND = 1_000_000.0
  }
}

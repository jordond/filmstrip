package dev.jordond.filmstrip.effects.filters.bloom

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.effects.StepShaderProgram
import dev.jordond.filmstrip.effects.filters.internal.requireGles3
import dev.jordond.filmstrip.effects.filters.internal.toGlSteps
import dev.jordond.filmstrip.effects.stepTargetFormat

internal class BloomEffect(
  private val bloom: Bloom,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram {
    if (useHdr) throw VideoFrameProcessingException("Bloom requires SDR, and this frame processor runs in HDR.")
    try {
      requireGles3("Bloom", GlUtil.getContextMajorVersion())
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }
    return bloomShaderProgram(bloom, stepTargetFormat(GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()))
  }

  override fun equals(other: Any?): Boolean = this === other || (other is BloomEffect && bloom == other.bloom)

  override fun hashCode(): Int = bloom.hashCode()
}

internal fun bloomShaderProgram(
  bloom: Bloom,
  targetFormat: Int,
): StepShaderProgram =
  StepShaderProgram(BloomShader.steps(bloom).toGlSteps(), targetFormat, useHighPrecisionColorComponents = false)

package dev.jordond.filmstrip.effects.filters.digicam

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

internal class DigicamEffect(
  private val digicam: Digicam,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram {
    if (useHdr) throw VideoFrameProcessingException("Digicam requires SDR, and this frame processor runs in HDR.")
    try {
      requireGles3("Digicam", GlUtil.getContextMajorVersion())
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }
    return digicamShaderProgram(digicam, stepTargetFormat(GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()))
  }

  override fun equals(other: Any?): Boolean = this === other || (other is DigicamEffect && digicam == other.digicam)

  override fun hashCode(): Int = digicam.hashCode()
}

internal fun digicamShaderProgram(
  digicam: Digicam,
  targetFormat: Int,
): StepShaderProgram =
  StepShaderProgram(
    DigicamShader.steps(digicam).toGlSteps(mapOf(DigicamShader.FLIP_V to floatArrayOf(1f))),
    targetFormat,
    useHighPrecisionColorComponents = false,
  )

package dev.jordond.filmstrip.effects.filters.film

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

internal class FilmEffect(
  private val film: Film,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram {
    if (useHdr) throw VideoFrameProcessingException("Film requires SDR, and this frame processor runs in HDR.")
    try {
      requireGles3("Film", GlUtil.getContextMajorVersion())
    } catch (e: GlUtil.GlException) {
      throw VideoFrameProcessingException(e)
    }
    return filmShaderProgram(film, stepTargetFormat(GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()))
  }

  override fun equals(other: Any?): Boolean = this === other || (other is FilmEffect && film == other.film)

  override fun hashCode(): Int = film.hashCode()
}

internal fun filmShaderProgram(
  film: Film,
  targetFormat: Int,
): StepShaderProgram =
  StepShaderProgram(
    FilmShader.steps(film).toGlSteps(mapOf(FilmShader.FLIP_V to floatArrayOf(1f))),
    targetFormat,
    useHighPrecisionColorComponents = false,
  )

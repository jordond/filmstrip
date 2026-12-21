package dev.jordond.filmstrip.effects.spatial

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.GlStep
import dev.jordond.filmstrip.effects.StepShaderProgram
import dev.jordond.filmstrip.effects.color.HdrColorMatrixUniforms
import dev.jordond.filmstrip.effects.media3SignalUniforms
import dev.jordond.filmstrip.effects.stepTargetFormat
import dev.jordond.filmstrip.media.HdrTransfer

internal class SpatialGlEffect private constructor(
  val spec: EffectSpec,
  val transfer: HdrTransfer?,
  private val steps: (HdrColorMatrixUniforms?) -> List<SpatialStep>,
) : GlEffect {
  constructor(blur: GaussianBlur, transfer: HdrTransfer?) :
    this(blur, transfer, { SpatialShader.blurSteps(blur, it) })

  constructor(vignette: Vignette, transfer: HdrTransfer?) :
    this(vignette, transfer, { SpatialShader.vignetteSteps(vignette, it) })

  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram {
    val domain =
      when {
        !useHdr -> null
        transfer != null -> transfer.media3SignalUniforms
        else -> throw VideoFrameProcessingException("${spec.id} keeps no grade, and this frame processor runs in HDR.")
      }
    return StepShaderProgram(
      stepsIn(domain),
      stepTargetFormat(GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()),
      useHighPrecisionColorComponents = useHdr,
    )
  }

  fun stepsIn(domain: HdrColorMatrixUniforms?): List<GlStep> =
    steps(domain).map { step ->
      GlStep(
        step.name,
        step.fragment,
        step.reads.mapValues { (_, source) -> if (source == SpatialShader.INPUT) StepShaderProgram.INPUT else source },
        step.targetAt,
      ) { _, width, height -> step.uniformsAt(width, height) }
    }

  override fun equals(other: Any?): Boolean =
    this === other || (other is SpatialGlEffect && spec == other.spec && transfer == other.transfer)

  override fun hashCode(): Int = HASH * spec.hashCode() + transfer.hashCode()

  private companion object {
    const val HASH = 31
  }
}

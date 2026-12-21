package dev.jordond.filmstrip.media3.internal.fill

import android.content.Context
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.effects.media3BlendLightGlsl
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.FullFramePass

internal class FillFlatten(
  private val color: ArgbColor,
  private val transfer: HdrTransfer? = null,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram {
    val held = transfer.takeIf { useHdr }
    val fill = fillComponents(color, held)
    return FullFramePass(useHdr, fragmentShader(media3BlendLightGlsl(held))) { setFloatsUniform("uFill", fill) }
  }

  override fun equals(other: Any?): Boolean =
    this === other || (other is FillFlatten && color == other.color && transfer == other.transfer)

  override fun hashCode(): Int = HASH * color.argb + transfer.hashCode()

  private companion object {
    const val HASH = 31
  }
}

private fun fragmentShader(blendLight: String): String =
  """
  #version 100
  precision highp float;
  uniform sampler2D uTexSampler;
  uniform vec3 uFill;
  varying vec2 vTexSamplingCoord;
  $blendLight
  void main() {
    vec4 src = texture2D(uTexSampler, vTexSamplingCoord);
    gl_FragColor = vec4(fromBlendLight(mix(toBlendLight(uFill), toBlendLight(src.rgb), src.a)), 1.0);
  }
  """.trimIndent()

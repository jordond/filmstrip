package dev.jordond.filmstrip.media3.internal

import android.content.Context
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

internal data object StraightAlphaHead : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = FullFramePass(useHdr, FRAGMENT_SHADER)
}

private val FRAGMENT_SHADER =
  """
  #version 100
  precision highp float;
  uniform sampler2D uTexSampler;
  varying vec2 vTexSamplingCoord;
  void main() {
    vec4 frame = texture2D(uTexSampler, vTexSamplingCoord);
    vec3 straight = frame.a > 0.0 ? frame.rgb / frame.a : vec3(0.0);
    gl_FragColor = vec4(straight, frame.a);
  }
  """.trimIndent()

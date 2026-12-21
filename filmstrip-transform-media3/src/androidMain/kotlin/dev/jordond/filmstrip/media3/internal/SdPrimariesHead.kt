package dev.jordond.filmstrip.media3.internal

import android.content.Context
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.color.BT709_ALPHA
import dev.jordond.filmstrip.color.BT709_BETA
import dev.jordond.filmstrip.color.BT709_SLOPE
import dev.jordond.filmstrip.color.POWER_SEGMENT_EXPONENT
import dev.jordond.filmstrip.color.sdPrimariesToBt709

internal data class SdPrimariesHead(
  val primaries: Int,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram {
    check(!useHdr) { "An SD clip is never drawn into an HDR pipeline." }
    return FullFramePass(useHdr, sdPrimariesShader(primaries))
  }
}

internal fun sdPrimariesShader(primaries: Int): String =
  """
  #version 100
  precision highp float;
  uniform sampler2D uTexSampler;
  varying vec2 vTexSamplingCoord;
  const mat3 PRIMARIES = ${sdPrimariesToBt709(primaries).glslColumnMajor()};
  vec3 bt709Light(vec3 signal) {
    vec3 power = pow((signal + $BT709_ALPHA - 1.0) / $BT709_ALPHA, vec3(1.0 / $POWER_SEGMENT_EXPONENT));
    return mix(signal / $BT709_SLOPE, power, step($BT709_SLOPE * $BT709_BETA, signal));
  }
  vec3 bt709Signal(vec3 light) {
    vec3 power = $BT709_ALPHA * pow(light, vec3($POWER_SEGMENT_EXPONENT)) - ($BT709_ALPHA - 1.0);
    return mix(light * $BT709_SLOPE, power, step($BT709_BETA, light));
  }
  void main() {
    vec4 frame = texture2D(uTexSampler, vTexSamplingCoord);
    vec3 light = bt709Light(clamp(frame.rgb, 0.0, 1.0));
    gl_FragColor = vec4(bt709Signal(clamp(PRIMARIES * light, 0.0, 1.0)), frame.a);
  }
  """.trimIndent()

private fun DoubleArray.glslColumnMajor(): String =
  (0 until COLUMNS)
    .flatMap { column -> (0 until COLUMNS).map { row -> this[row * COLUMNS + column] } }
    .joinToString(", ", prefix = "mat3(", postfix = ")")

private const val COLUMNS = 3

package dev.jordond.filmstrip.media3.internal.route

import dev.jordond.filmstrip.color.BT2020_DECODE_ROWS
import dev.jordond.filmstrip.color.BT2020_ENCODE_ROWS
import dev.jordond.filmstrip.color.ChannelTriple
import dev.jordond.filmstrip.color.HLG_A
import dev.jordond.filmstrip.color.HLG_B
import dev.jordond.filmstrip.color.HLG_C
import dev.jordond.filmstrip.color.TEN_BIT_CHROMA_MID
import dev.jordond.filmstrip.color.TEN_BIT_CHROMA_RANGE
import dev.jordond.filmstrip.color.TEN_BIT_LUMA_FLOOR
import dev.jordond.filmstrip.color.TEN_BIT_LUMA_RANGE
import dev.jordond.filmstrip.color.TEN_BIT_MAX_CODE
import dev.jordond.filmstrip.effects.color.HLG_OOTF_GLSL
import dev.jordond.filmstrip.effects.color.glsl
import dev.jordond.filmstrip.effects.media3BlendLightGlsl
import dev.jordond.filmstrip.media.HdrTransfer

internal val GPU_FP16_TARGET_FLOOR: Float = 1f / 16384f

internal fun laneLightMixGlsl(transfer: HdrTransfer?): String =
  """
  ${mixGlsl(transfer)}
  vec3 flushedLight(vec3 light) {
    return light * step(vec3(${GPU_FP16_TARGET_FLOOR.glsl()}), abs(light));
  }
  """.trimIndent()

private fun mixGlsl(transfer: HdrTransfer?): String =
  if (transfer == HdrTransfer.Hlg) {
    HLG_PLANE_MIX_GLSL
  } else {
    """
    ${media3BlendLightGlsl(transfer)}
    vec3 mixInLight(vec3 from, vec3 to, float progress) {
      vec3 earlier = toBlendLight(from);
      return fromBlendLight(earlier + (toBlendLight(to) - earlier) * progress);
    }
    """.trimIndent()
  }

private fun ChannelTriple.vec3(): String = "vec3(${this[0].glsl()}, ${this[1].glsl()}, ${this[2].glsl()})"

private val HLG_PLANE_MIX_GLSL =
  """
  $HLG_OOTF_GLSL
  const vec3 ENCODE_LUMA = ${BT2020_ENCODE_ROWS[0].vec3()};
  const vec3 ENCODE_CB = ${BT2020_ENCODE_ROWS[1].vec3()};
  const vec3 ENCODE_CR = ${BT2020_ENCODE_ROWS[2].vec3()};
  const vec3 DECODE_RED = ${BT2020_DECODE_ROWS[0].vec3()};
  const vec3 DECODE_GREEN = ${BT2020_DECODE_ROWS[1].vec3()};
  const vec3 DECODE_BLUE = ${BT2020_DECODE_ROWS[2].vec3()};
  const vec3 PLANE_FLOOR =
    vec3(${TEN_BIT_LUMA_FLOOR.glsl()}, ${TEN_BIT_CHROMA_MID.glsl()}, ${TEN_BIT_CHROMA_MID.glsl()});
  const vec3 PLANE_RANGE =
    vec3(${TEN_BIT_LUMA_RANGE.glsl()}, ${TEN_BIT_CHROMA_RANGE.glsl()}, ${TEN_BIT_CHROMA_RANGE.glsl()});
  const float CODE_MAX = ${TEN_BIT_MAX_CODE.glsl()};
  vec3 hlgSignal(vec3 scene) {
    vec3 value = max(scene, 0.0);
    vec3 high = ${HLG_A.glsl()} * log(max(12.0 * value - ${HLG_B.glsl()}, 1.0e-6)) + ${HLG_C.glsl()};
    return clamp(mix(sqrt(3.0 * value), high, step(vec3(1.0 / 12.0), value)), 0.0, 1.0);
  }
  vec3 hlgScene(vec3 signal) {
    vec3 value = clamp(signal, 0.0, 1.0);
    vec3 high = (exp((value - ${HLG_C.glsl()}) / ${HLG_A.glsl()}) + ${HLG_B.glsl()}) / 12.0;
    return mix(value * value / 3.0, high, step(vec3(0.5), value));
  }
  vec3 planeCodes(vec3 signal) {
    vec3 ycc = vec3(dot(ENCODE_LUMA, signal), dot(ENCODE_CB, signal), dot(ENCODE_CR, signal));
    return clamp(floor(PLANE_FLOOR + PLANE_RANGE * ycc + 0.5), 0.0, CODE_MAX);
  }
  vec3 planeSignal(vec3 codes) {
    vec3 ycc = (codes - PLANE_FLOOR) / PLANE_RANGE;
    return clamp(vec3(dot(DECODE_RED, ycc), dot(DECODE_GREEN, ycc), dot(DECODE_BLUE, ycc)), 0.0, 1.0);
  }
  vec3 writtenLight(vec3 scene) {
    vec3 codes = planeCodes(floor(hlgSignal(scene) * CODE_MAX + 0.5) / CODE_MAX);
    return hlgDisplayFromScene(hlgScene(planeSignal(codes)));
  }
  vec3 mixInLight(vec3 from, vec3 to, float progress) {
    vec3 earlier = writtenLight(from);
    vec3 mixed = progress * writtenLight(to) + (1.0 - progress) * earlier;
    return hlgScene(planeSignal(planeCodes(hlgSignal(hlgSceneFromDisplay(mixed)))));
  }
  """.trimIndent()

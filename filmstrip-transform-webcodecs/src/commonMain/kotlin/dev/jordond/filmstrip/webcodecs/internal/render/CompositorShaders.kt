@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.color.BT2020_CB_SCALE
import dev.jordond.filmstrip.color.BT2020_CR_SCALE
import dev.jordond.filmstrip.color.BT2020_LUMA_B
import dev.jordond.filmstrip.color.BT2020_LUMA_G
import dev.jordond.filmstrip.color.BT2020_LUMA_R
import dev.jordond.filmstrip.color.HDR_REFERENCE_WHITE_NITS
import dev.jordond.filmstrip.color.SDR_DISPLAY_GAMMA
import dev.jordond.filmstrip.color.TEN_BIT_CHROMA_MID
import dev.jordond.filmstrip.color.TEN_BIT_CHROMA_RANGE
import dev.jordond.filmstrip.color.TEN_BIT_LUMA_FLOOR
import dev.jordond.filmstrip.color.TEN_BIT_LUMA_RANGE
import dev.jordond.filmstrip.color.TEN_BIT_MAX_CODE
import dev.jordond.filmstrip.effects.color.HDR_COLOR_MATRIX_GLSL
import dev.jordond.filmstrip.effects.color.displayLightGradeGlsl
import dev.jordond.filmstrip.effects.color.glsl
import dev.jordond.filmstrip.media.HdrTransfer
import kotlin.js.ExperimentalWasmJsInterop

internal val COMPOSITE_VERTEX_SHADER =
  """
  #version 300 es
  in vec2 aPosition;
  uniform mat3 uTexMatrix;
  uniform vec2 uQuadScale;
  uniform vec2 uQuadOffset;
  out vec2 vTexCoord;
  void main() {
    vec2 uv = aPosition * 0.5 + 0.5;
    vTexCoord = (uTexMatrix * vec3(uv, 1.0)).xy;
    gl_Position = vec4(aPosition * uQuadScale + uQuadOffset, 0.0, 1.0);
  }
  """.trimIndent()

internal val FULLSCREEN_VERTEX_SHADER =
  """
  #version 300 es
  in vec2 aPosition;
  out vec2 vTexCoord;
  void main() {
    vTexCoord = aPosition * 0.5 + 0.5;
    gl_Position = vec4(aPosition, 0.0, 1.0);
  }
  """.trimIndent()

internal fun compositeFragmentShader(transfer: HdrTransfer?): String =
  if (transfer == null) {
    """
    #version 300 es
    precision mediump float;
    uniform sampler2D uTexSampler;
    uniform highp mat4 uColorMatrix;
    uniform highp mat4 uCompositionColorMatrix;
    uniform highp float uOpacity;
    in highp vec2 vTexCoord;
    out vec4 outColor;
    $CLIP_TEXEL_GLSL
    void main() {
      vec4 c = clipTexel(vTexCoord);
      highp vec3 graded = clamp((uColorMatrix * vec4(c.rgb, 1.0)).rgb, 0.0, 1.0);
      graded = clamp((uCompositionColorMatrix * vec4(graded, 1.0)).rgb, 0.0, 1.0);
      outColor = vec4(graded, c.a * uOpacity);
    }
    """.trimIndent()
  } else {
    """
    #version 300 es
    precision highp float;
    uniform sampler2D uTexSampler;
    uniform mat4 uColorMatrix;
    uniform mat4 uCompositionColorMatrix;
    uniform float uWhite;
    uniform float uDisplayGamma;
    uniform float uOotfGamma;
    uniform float uCeiling;
    uniform float uOpacity;
    in vec2 vTexCoord;
    out vec4 outColor;
    $HDR_COLOR_MATRIX_GLSL
    ${transfer.displayLightGradeGlsl()}
    $CLIP_TEXEL_GLSL
    void main() {
      vec4 c = clipTexel(vTexCoord);
      vec3 graded =
        filmstripGradeHdr(toGradeLight(c.rgb), uColorMatrix, uWhite, uDisplayGamma, uOotfGamma, uCeiling);
      graded =
        filmstripGradeHdr(graded, uCompositionColorMatrix, uWhite, uDisplayGamma, uOotfGamma, uCeiling);
      outColor = vec4(fromGradeLight(graded), c.a * uOpacity);
    }
    """.trimIndent()
  }

private val CLIP_TEXEL_GLSL =
  """
  uniform highp mat3 uLevelMatrix[$MAX_LEVELS];
  uniform highp vec4 uLevelBox[$MAX_LEVELS];
  uniform highp vec4 uOutside[$MAX_LEVELS];
  uniform int uLevelCount;
  uniform bool uCornersTested;
  vec4 clipTexel(highp vec2 at) {
    highp vec2 point = at;
    for (int i = $MAX_LEVELS - 1; i >= 0; --i) {
      if (i >= uLevelCount) continue;
      if (any(lessThan(point, uLevelBox[i].xy)) || any(greaterThan(point, uLevelBox[i].zw))) return uOutside[i];
      point = (uLevelMatrix[i] * vec3(point, 1.0)).xy;
    }
    if (uCornersTested && (any(lessThan(point, vec2(0.0))) || any(greaterThan(point, vec2(1.0))))) {
      return vec4(0.0, 0.0, 0.0, 1.0);
    }
    return texture(uTexSampler, point);
  }
  """.trimIndent()

internal fun unpackShader(transfer: HdrTransfer): String =
  """
  #version 300 es
  precision highp float;
  precision highp usampler2D;
  $PLANE_SIGNAL_GLSL
  ${eotfGlsl(transfer)}
  void main() {
    vec3 nits = eotf(planeSignal());
    outColor = vec4(nits / ${HDR_REFERENCE_WHITE_NITS.glsl()}, 1.0);
  }
  """.trimIndent()

internal fun toneMapShader(transfer: HdrTransfer): String =
  """
  #version 300 es
  precision highp float;
  precision highp usampler2D;
  $PLANE_SIGNAL_GLSL
  ${toneMapGlsl(transfer)}
  void main() {
    outColor = vec4(toneMappedSdr(planeSignal()), 1.0);
  }
  """.trimIndent()

private val PLANE_SIGNAL_GLSL =
  """
  uniform usampler2D uY;
  uniform usampler2D uU;
  uniform usampler2D uV;
  in vec2 vTexCoord;
  out vec4 outColor;
  float code(usampler2D plane) {
    return float(texture(plane, vec2(vTexCoord.x, 1.0 - vTexCoord.y)).r);
  }
  vec3 planeSignal() {
    float y = (code(uY) - ${TEN_BIT_LUMA_FLOOR.glsl()}) / ${TEN_BIT_LUMA_RANGE.glsl()};
    float cb = (code(uU) - ${TEN_BIT_CHROMA_MID.glsl()}) / ${TEN_BIT_CHROMA_RANGE.glsl()};
    float cr = (code(uV) - ${TEN_BIT_CHROMA_MID.glsl()}) / ${TEN_BIT_CHROMA_RANGE.glsl()};
    float r = y + ${BT2020_CR_SCALE.glsl()} * cr;
    float b = y + ${BT2020_CB_SCALE.glsl()} * cb;
    float g = (y - ${BT2020_LUMA_R.glsl()} * r - ${BT2020_LUMA_B.glsl()} * b) / ${BT2020_LUMA_G.glsl()};
    return clamp(vec3(r, g, b), 0.0, 1.0);
  }
  """.trimIndent()

internal fun packShader(transfer: HdrTransfer): String =
  """
  #version 300 es
  precision highp float;
  uniform sampler2D uTexSampler;
  uniform vec2 uSize;
  out vec4 outColor;
  ${oetfGlsl(transfer)}
  vec3 signalAt(vec2 pixel) {
    vec3 light = texture(uTexSampler, (pixel + 0.5) / uSize).rgb;
    return oetf(max(light, 0.0) * ${HDR_REFERENCE_WHITE_NITS.glsl()});
  }
  vec3 ycc(vec3 rgb) {
    float y = ${BT2020_LUMA_R.glsl()} * rgb.r + ${BT2020_LUMA_G.glsl()} * rgb.g + ${BT2020_LUMA_B.glsl()} * rgb.b;
    return vec3(y, (rgb.b - y) / ${BT2020_CB_SCALE.glsl()}, (rgb.r - y) / ${BT2020_CR_SCALE.glsl()});
  }
  vec4 pack2(float first, float second) {
    float a = clamp(floor(first + 0.5), 0.0, ${TEN_BIT_MAX_CODE.glsl()});
    float b = clamp(floor(second + 0.5), 0.0, ${TEN_BIT_MAX_CODE.glsl()});
    return vec4(mod(a, 256.0), floor(a / 256.0), mod(b, 256.0), floor(b / 256.0)) / 255.0;
  }
  void main() {
    float x = floor(gl_FragCoord.x);
    float y = floor(gl_FragCoord.y);
    float h = uSize.y;
    if (y < h) {
      float row = h - 1.0 - y;
      float first = ycc(signalAt(vec2(2.0 * x, row))).x;
      float second = ycc(signalAt(vec2(2.0 * x + 1.0, row))).x;
      outColor =
        pack2(
          ${TEN_BIT_LUMA_FLOOR.glsl()} + ${TEN_BIT_LUMA_RANGE.glsl()} * first,
          ${TEN_BIT_LUMA_FLOOR.glsl()} + ${TEN_BIT_LUMA_RANGE.glsl()} * second
        );
      return;
    }
    if (x >= uSize.x / 4.0) {
      outColor = vec4(0.0);
      return;
    }
    bool isCr = y >= 1.5 * h;
    float chromaRow = isCr ? y - 1.5 * h : y - h;
    float top = h - 1.0 - 2.0 * chromaRow;
    float bottom = top - 1.0;
    float samples[2];
    for (int k = 0; k < 2; k++) {
      float left = 4.0 * x + 2.0 * float(k);
      vec3 mean =
        (ycc(signalAt(vec2(left, top))) +
          ycc(signalAt(vec2(left + 1.0, top))) +
          ycc(signalAt(vec2(left, bottom))) +
          ycc(signalAt(vec2(left + 1.0, bottom)))) * 0.25;
      samples[k] = isCr ? mean.z : mean.y;
    }
    outColor =
      pack2(
        ${TEN_BIT_CHROMA_MID.glsl()} + ${TEN_BIT_CHROMA_RANGE.glsl()} * samples[0],
        ${TEN_BIT_CHROMA_MID.glsl()} + ${TEN_BIT_CHROMA_RANGE.glsl()} * samples[1]
      );
  }
  """.trimIndent()

internal val PRESENT_FRAGMENT_SHADER =
  """
  #version 300 es
  precision highp float;
  uniform sampler2D uTexSampler;
  in vec2 vTexCoord;
  out vec4 outColor;
  void main() {
    vec3 light = clamp(texture(uTexSampler, vTexCoord).rgb, 0.0, 1.0);
    outColor = vec4(pow(light, vec3(1.0 / ${SDR_DISPLAY_GAMMA.glsl()})), 1.0);
  }
  """.trimIndent()

internal val MIX_FRAGMENT_SHADER =
  """
  #version 300 es
  precision highp float;
  uniform sampler2D uFrame;
  uniform vec3 uColour;
  uniform float uProgress;
  uniform float uColourIsLater;
  in vec2 vTexCoord;
  out vec4 outColor;
  void main() {
    vec3 frame = texture(uFrame, vTexCoord).rgb;
    vec3 from = uColourIsLater > 0.5 ? frame : uColour;
    vec3 to = uColourIsLater > 0.5 ? uColour : frame;
    outColor = vec4(from + (to - from) * uProgress, 1.0);
  }
  """.trimIndent()

internal val EDGE_FRAGMENT_SHADER =
  """
  #version 300 es
  precision highp float;
  precision highp int;
  uniform sampler2D uFrom;
  uniform sampler2D uTo;
  uniform vec3 uColour;
  uniform int uColourSide;
  uniform int uMotion;
  uniform int uAcross;
  uniform int uReversed;
  uniform int uExtent;
  uniform int uPx;
  out vec4 outColor;
  ivec2 texelAt(ivec2 at, int distance) {
    int along = uReversed == 1 ? uExtent - 1 - distance : distance;
    return uAcross == 1 ? ivec2(along, at.y) : ivec2(at.x, along);
  }
  void main() {
    ivec2 at = ivec2(gl_FragCoord.xy);
    int coord = uAcross == 1 ? at.x : at.y;
    int distance = uReversed == 1 ? uExtent - 1 - coord : coord;
    vec3 picked;
    if (distance < uPx) {
      int read = uMotion == ${EdgeMotion.Wipe.ordinal} ? distance : distance + uExtent - uPx;
      bool colour = uColourSide == ${ColourSide.Later.ordinal};
      picked = colour ? uColour : texelFetch(uTo, texelAt(at, read), 0).rgb;
    } else {
      int read = uMotion == ${EdgeMotion.Push.ordinal} ? distance - uPx : distance;
      bool colour = uColourSide == ${ColourSide.Earlier.ordinal};
      picked = colour ? uColour : texelFetch(uFrom, texelAt(at, read), 0).rgb;
    }
    outColor = vec4(picked, 1.0);
  }
  """.trimIndent()

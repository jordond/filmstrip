package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effects.color.glsl

/**
 * [motionField] and the blur it drives as GLSL ES 3.0 fragment shaders, which the browser and media3 both run.
 *
 * Each one covers its whole target and reads where it is from `gl_FragCoord`, so any vertex shader that draws a full
 * quad fits. Every target but the blur's is an eight bit RGBA texture at the size of [motionSizeOf], read without
 * filtering. The one exception is the luma, which needs mipmaps and linear filtering between texels.
 *
 * A picture is drawn in this order.
 *
 * 1. [luma] shrinks the frame onto a luma texture. A backend keeps it for the frames after.
 * 2. Every shader of [SEARCHES] runs in turn, each on a target of [MotionFigures.SEARCHES] own level.
 * 3. [MATCH] grades what the last search found, [KEPT] reads a cut off that onto a single pixel and [FIELD] puts the
 *    three together.
 * 4. [blur] draws the frame along the field.
 */
@InternalFilmstripApi
public object ShutterShader {
  /**
   * Shrinks `uFrame` to the luma of a target of `uSize`.
   *
   * @param alpha How the frame carries its alpha.
   */
  @InternalFilmstripApi
  public fun luma(alpha: FootageAlpha): String {
    val shows = if (alpha == FootageAlpha.Straight) "read.a" else "1.0"
    return """
      $HEADER
      uniform sampler2D uFrame;
      uniform vec2 uSize;
      void main() {
        float sum = 0.0;
        for (int row = 0; row < $LUMA_TAPS; row++) {
          for (int column = 0; column < $LUMA_TAPS; column++) {
            vec2 inside = (vec2(column, row) + 0.5) / float($LUMA_TAPS);
            vec4 read = textureLod(uFrame, (gl_FragCoord.xy - 0.5 + inside) / uSize, 0.0);
            sum += $shows * dot(read.rgb, vec3($LUMA_WEIGHTS));
          }
        }
        outColor = vec4(vec3(sum / float(${LUMA_TAPS * LUMA_TAPS})), 1.0);
      }
      """.trimIndent()
  }

  /**
   * One shader for each of [MotionFigures.SEARCHES], which finds how `uAfter` moved from `uBefore`. Each one after the
   * first starts from the target of the one before, as `uMotion`.
   */
  @InternalFilmstripApi
  public val SEARCHES: List<String> =
    MotionFigures.SEARCHES.mapIndexed { index, search ->
      val last = MotionFigures.SEARCHES.getOrNull(index - 1)
      val start =
        when {
          last == null -> "return vec2(0.0);"
          last.level == search.level -> "return fromBytes(texelFetch(uMotion, cell, 0));"
          else -> "return 2.0 * motionAt(vec2(cell) / 2.0 - 0.25);"
        }
      searchShader(search, start)
    }

  /**
   * Grades the last target of [SEARCHES], as `uMotion`, by how well `uAfter` matches `uBefore` along it.
   */
  @InternalFilmstripApi
  public val MATCH: String =
    """
    $HEADER
    $BYTES
    uniform sampler2D uBefore;
    uniform sampler2D uAfter;
    uniform sampler2D uMotion;
    void main() {
      ivec2 cell = ivec2(gl_FragCoord.xy);
      ivec2 size = textureSize(uAfter, 0);
      vec2 differences[${MATCH_SIDE * MATCH_SIDE}];
      for (int i = 0; i < ${MATCH_SIDE * MATCH_SIDE}; i++) {
        ivec2 at = clamp(cell + ivec2(i % $MATCH_SIDE, i / $MATCH_SIDE) - $MATCH_REACH, ivec2(0), size - 1);
        vec2 from = vec2(at) + 0.5 - fromBytes(texelFetch(uMotion, at, 0));
        float code = texelFetch(uAfter, at, 0).r;
        float moved = textureLod(uBefore, from / vec2(size), 0.0).r;
        float still = texelFetch(uBefore, at, 0).r;
        differences[i] = (code - vec2(moved, still)) * 255.0;
      }
      vec2 errors = vec2(0.0);
      for (int down = -$WINDOW; down <= $WINDOW; down++) {
        for (int across = -$WINDOW; across <= $WINDOW; across++) {
          ivec2 at = clamp(cell + ivec2(across, down), ivec2(0), size - 1);
          vec2 sum = vec2(0.0);
          for (int row = -$DETAIL; row <= $DETAIL; row++) {
            for (int column = -$DETAIL; column <= $DETAIL; column++) {
              ivec2 near = clamp(at + ivec2(column, row), ivec2(0), size - 1) - cell + $MATCH_REACH;
              sum += differences[near.y * $MATCH_SIDE + near.x];
            }
          }
          errors += min(abs(sum) / $DETAIL_CELLS, vec2($ERROR_CAP));
        }
      }
      outColor = toBytes(errors / $WINDOW_CELLS / $MATCH_SCALE);
    }
    """.trimIndent()

  /**
   * Reads how much of the motion a cut leaves, from none to all, off the target of [MATCH] as `uMatch`.
   */
  @InternalFilmstripApi
  public val KEPT: String =
    """
    $HEADER
    $BYTES
    $LEFT
    uniform sampler2D uMatch;
    void main() {
      ivec2 size = textureSize(uMatch, 0);
      vec2 errors = vec2(0.0);
      float count = 0.0;
      for (int row = ${CUT_STRIDE / 2}; row < size.y; row += $CUT_STRIDE) {
        for (int column = ${CUT_STRIDE / 2}; column < size.x; column += $CUT_STRIDE) {
          errors += fromBytes(texelFetch(uMatch, ivec2(column, row), 0)) * $MATCH_SCALE;
          count += 1.0;
        }
      }
      float poor = 1.0 - ${MotionFigures.CUT_MATCH.left("errors.x / count")};
      float share = errors.y > 0.0 ? errors.x / errors.y : 0.0;
      float unlike = 1.0 - ${MotionFigures.CUT_GAIN.left("share")};
      outColor = vec4(1.0 - poor * unlike);
    }
    """.trimIndent()

  /**
   * Puts the last target of [SEARCHES], as `uMotion`, the target of [MATCH], as `uMatch`, and the target of [KEPT], as
   * `uKept`, together into the field [blur] reads.
   */
  @InternalFilmstripApi
  public val FIELD: String =
    """
    $HEADER
    $BYTES
    $LEFT
    uniform sampler2D uMotion;
    uniform sampler2D uMatch;
    uniform sampler2D uKept;
    void main() {
      ivec2 cell = ivec2(gl_FragCoord.xy);
      ivec2 size = textureSize(uMotion, 0);
      vec2 sum = vec2(0.0);
      for (int down = -$SMOOTH; down <= $SMOOTH; down++) {
        for (int across = -$SMOOTH; across <= $SMOOTH; across++) {
          ivec2 at = clamp(cell + ivec2(across, down), ivec2(0), size - 1);
          vec2 errors = fromBytes(texelFetch(uMatch, at, 0)) * $MATCH_SCALE;
          float share = errors.x / (errors.y + ${MotionFigures.GAIN_FLOOR.literal()});
          float trust = ${MotionFigures.POOR_MATCH.left("errors.x")} * ${MotionFigures.POOR_GAIN.left("share")};
          sum += fromBytes(texelFetch(uMotion, at, 0)) * trust;
        }
      }
      outColor = toBytes(sum / $SMOOTH_CELLS * texelFetch(uKept, ivec2(0), 0).r);
    }
    """.trimIndent()

  /**
   * Draws `uFrame` along `uField`, the target of [FIELD], by `uScale` of its motion.
   *
   * @param alpha How the frame carries its alpha, which the result carries the same way.
   */
  @InternalFilmstripApi
  public fun blur(alpha: FootageAlpha): String =
    when (alpha) {
      FootageAlpha.Opaque -> {
        blurShader(OPAQUE_TAP, "vec4(sum.rgb / float($SHUTTER_TAPS), 1.0)")
      }
      FootageAlpha.Premultiplied -> {
        blurShader(PREMULTIPLIED_TAP, "sum / float($SHUTTER_TAPS)")
      }
      FootageAlpha.Straight -> {
        blurShader(
          STRAIGHT_TAP,
          "sum.a > 0.0 ? vec4(sum.rgb / sum.a, sum.a / float($SHUTTER_TAPS)) : vec4(0.0)",
        )
      }
    }
}

/**
 * How a frame carries its alpha.
 */
@InternalFilmstripApi
public enum class FootageAlpha {
  /**
   * The frame has none.
   */
  Opaque,

  /**
   * Its colours are not multiplied by it.
   */
  Straight,

  /**
   * Its colours are already multiplied by it.
   */
  Premultiplied,
}

private const val OPAQUE_TAP =
  """vec4 tap(vec2 at) {
      return vec4(textureLod(uFrame, at, 0.0).rgb, 1.0);
    }"""

private const val PREMULTIPLIED_TAP =
  """vec4 tap(vec2 at) {
      return textureLod(uFrame, at, 0.0);
    }"""

private const val STRAIGHT_TAP =
  """vec4 texel(ivec2 at, ivec2 size) {
      vec4 read = texelFetch(uFrame, clamp(at, ivec2(0), size - 1), 0);
      return vec4(read.rgb * read.a, read.a);
    }
    vec4 tap(vec2 at) {
      ivec2 size = textureSize(uFrame, 0);
      vec2 point = at * vec2(size) - 0.5;
      ivec2 low = ivec2(floor(point));
      vec2 inside = fract(point);
      vec4 near = mix(texel(low, size), texel(low + ivec2(1, 0), size), inside.x);
      vec4 far = mix(texel(low + ivec2(0, 1), size), texel(low + ivec2(1, 1), size), inside.x);
      return mix(near, far, inside.y);
    }"""

private val LUMA_WEIGHTS = MotionFigures.LUMA.joinToString { it.literal() }

private const val HEADER =
  """#version 300 es
    precision highp float;
    precision highp int;
    precision highp sampler2D;
    out vec4 outColor;"""

private const val BYTES =
  """vec4 toBytes(vec2 value) {
      vec2 code = clamp(floor(value * 1024.0 + 32768.5), 0.0, 65535.0);
      vec2 high = floor(code / 256.0);
      return vec4(high, code - high * 256.0) / 255.0;
    }
    vec2 fromBytes(vec4 bytes) {
      vec4 code = floor(bytes * 255.0 + 0.5);
      return (code.xy * 256.0 + code.zw - 32768.0) / 1024.0;
    }"""

private const val LEFT =
  """float left(float value, float start, float end) {
      return clamp((end - value) / (end - start), 0.0, 1.0);
    }"""

private fun motionAtGlsl(name: String): String =
  """vec2 motionAt(vec2 point) {
      ivec2 size = textureSize($name, 0);
      vec2 at = clamp(point, vec2(0.0), vec2(size - 1));
      ivec2 low = ivec2(floor(at));
      ivec2 high = min(low + 1, size - 1);
      vec2 inside = fract(at);
      vec2 near =
        mix(fromBytes(texelFetch($name, low, 0)), fromBytes(texelFetch($name, ivec2(high.x, low.y), 0)), inside.x);
      vec2 far =
        mix(fromBytes(texelFetch($name, ivec2(low.x, high.y), 0)), fromBytes(texelFetch($name, high, 0)), inside.x);
      return mix(near, far, inside.y);
    }"""

private fun searchShader(
  search: MotionSearch,
  start: String,
): String {
  val side = search.radius * 2 + 1
  val step = search.step.literal()
  return """
    $HEADER
    $BYTES
    uniform sampler2D uBefore;
    uniform sampler2D uAfter;
    uniform sampler2D uMotion;
    ${motionAtGlsl("uMotion")}
    vec2 startOf(ivec2 cell) {
      $start
    }
    vec2 stepOf(int candidate) {
      return (vec2(candidate % $side, candidate / $side) - float(${search.radius})) * $step;
    }
    void main() {
      ivec2 cell = ivec2(gl_FragCoord.xy);
      ivec2 size = textureSize(uAfter, ${search.level});
      float costs[${side * side}];
      for (int i = 0; i < ${side * side}; i++) costs[i] = ${search.pull.literal()} * length(stepOf(i));
      for (int down = -$WINDOW; down <= $WINDOW; down++) {
        for (int across = -$WINDOW; across <= $WINDOW; across++) {
          ivec2 at = clamp(cell + ivec2(across, down), ivec2(0), size - 1);
          vec2 from = vec2(at) + 0.5 - startOf(at);
          float code = texelFetch(uAfter, at, ${search.level}).r;
          for (int i = 0; i < ${side * side}; i++) {
            float read = textureLod(uBefore, (from - stepOf(i)) / vec2(size), float(${search.level})).r;
            costs[i] += min(abs(code - read) * 255.0, $ERROR_CAP) / $WINDOW_CELLS;
          }
        }
      }
      int best = 0;
      for (int i = 1; i < ${side * side}; i++) if (costs[i] < costs[best]) best = i;
      int column = best % $side;
      int row = best / $side;
      float weights = 0.0;
      vec2 sum = vec2(0.0);
      for (int y = max(row - 1, 0); y <= min(row + 1, ${side - 1}); y++) {
        for (int x = max(column - 1, 0); x <= min(column + 1, ${side - 1}); x++) {
          int i = y * $side + x;
          float weight = exp((costs[best] - costs[i]) / ${MotionFigures.SOFTNESS.literal()});
          weights += weight;
          sum += weight * stepOf(i);
        }
      }
      outColor = toBytes(startOf(cell) + sum / weights);
    }
    """.trimIndent()
}

private fun blurShader(
  tap: String,
  result: String,
): String =
  """
  $HEADER
  $BYTES
  uniform sampler2D uFrame;
  uniform sampler2D uField;
  uniform float uScale;
  ${motionAtGlsl("uField")}
  $tap
  void main() {
    vec2 point = gl_FragCoord.xy / vec2(textureSize(uFrame, 0));
    vec2 grid = vec2(textureSize(uField, 0));
    vec2 motion = motionAt(point * grid - 0.5) * uScale / grid;
    vec4 sum = vec4(0.0);
    for (int i = 0; i < $SHUTTER_TAPS; i++) {
      sum += tap(point + motion * (float(i) / float(${SHUTTER_TAPS - 1}) - 0.5));
    }
    outColor = $result;
  }
  """.trimIndent()

private fun ClosedFloatingPointRange<Float>.left(value: String): String =
  "left($value, ${start.literal()}, ${endInclusive.literal()})"

private fun Float.literal(): String = toDouble().glsl()

private val WINDOW: Int get() = MotionFigures.WINDOW_RADIUS
private val WINDOW_CELLS: String get() = ((WINDOW * 2 + 1) * (WINDOW * 2 + 1)).toDouble().glsl()
private val DETAIL: Int get() = MotionFigures.DETAIL_RADIUS
private val DETAIL_CELLS: String get() = ((DETAIL * 2 + 1) * (DETAIL * 2 + 1)).toDouble().glsl()
private val MATCH_REACH: Int get() = WINDOW + DETAIL
private val MATCH_SIDE: Int get() = MATCH_REACH * 2 + 1
private val ERROR_CAP: String get() = MotionFigures.ERROR_CAP.literal()
private val SMOOTH: Int get() = MotionFigures.SMOOTH_RADIUS
private val SMOOTH_CELLS: String get() = ((SMOOTH * 2 + 1) * (SMOOTH * 2 + 1)).toDouble().glsl()
private val CUT_STRIDE: Int get() = MotionFigures.CUT_STRIDE

private const val MATCH_SCALE = "2.0"
private const val LUMA_TAPS = 6

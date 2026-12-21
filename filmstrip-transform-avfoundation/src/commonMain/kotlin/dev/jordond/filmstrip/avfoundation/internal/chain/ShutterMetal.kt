package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.transform.internal.MotionFigures
import dev.jordond.filmstrip.transform.internal.MotionSearch
import dev.jordond.filmstrip.transform.internal.SHUTTER_TAPS

internal const val SHUTTER_LUMA_ACROSS: String = "shutterLumaAcross"

internal const val SHUTTER_LUMA_DOWN: String = "shutterLumaDown"

internal const val SHUTTER_HALVE: String = "shutterHalve"

internal const val SHUTTER_ERRORS: String = "shutterErrors"

internal const val SHUTTER_CUT: String = "shutterCut"

internal const val SHUTTER_MOTION: String = "shutterMotion"

internal const val SHUTTER_BLUR: String = "shutterBlur"

internal fun shutterSearch(pass: Int): String = "shutterSearch$pass"

internal fun shutterMetal(): Map<String, String> =
  mapOf(
    SHUTTER_LUMA_ACROSS to LUMA_ACROSS,
    SHUTTER_LUMA_DOWN to LUMA_DOWN,
    SHUTTER_HALVE to HALVE,
    SHUTTER_ERRORS to ERRORS,
    SHUTTER_CUT to CUT,
    SHUTTER_MOTION to MOTION,
    SHUTTER_BLUR to BLUR,
  ).plus(MotionFigures.SEARCHES.indices.associate { shutterSearch(it) to searchMetal(it) })
    .mapValues { (_, body) -> HEADER + body }

private val HEADER =
  """
  #include <metal_stdlib>
  #include <CoreImage/CoreImage.h>
  using namespace metal;
  static float4 readAt(coreimage::sampler image, float2 at) {
    return image.sample(image.transform(at));
  }
  static float2 within(float2 at, float2 size) {
    return clamp(at, float2(0.5f), size - 0.5f);
  }
  static float leftOf(float value, float2 range) {
    return clamp((range.y - value) / (range.y - range.x), 0.0f, 1.0f);
  }
  """.trimIndent() + "\n"

private val LUMA_ACROSS =
  """
  static float lumaOf(float4 colour) {
    return dot(colour.rgb, float3(${MotionFigures.LUMA.joinToString { it.metal() }}));
  }
  extern "C" { namespace coreimage {
    [[stitchable]] float4 $SHUTTER_LUMA_ACROSS(
      sampler shown, sampler reference, float4 box, float cells, destination dest
    ) {
      float2 to = dest.coord();
      float span = box.z / cells;
      float left = (to.x - 0.5f) * span;
      float right = left + span;
      float2 sum = float2(0.0f);
      for (float column = floor(left); column < right; column += 1.0f) {
        float covered = min(column + 1.0f, right) - max(column, left);
        float2 at = box.xy + float2(min(column, box.z - 1.0f) + 0.5f, to.y);
        sum += covered * float2(lumaOf(readAt(shown, at)), lumaOf(readAt(reference, at)));
      }
      return float4(sum / span * 255.0f, 0.0f, 1.0f);
    }
  }}
  """.trimIndent()

private val LUMA_DOWN =
  """
  extern "C" { namespace coreimage {
    [[stitchable]] float4 $SHUTTER_LUMA_DOWN(sampler lumas, float rows, float cells, destination dest) {
      float2 to = dest.coord();
      float span = rows / cells;
      float top = (to.y - 0.5f) * span;
      float bottom = top + span;
      float2 sum = float2(0.0f);
      for (float row = floor(top); row < bottom; row += 1.0f) {
        float covered = min(row + 1.0f, bottom) - max(row, top);
        sum += covered * readAt(lumas, float2(to.x, rows - min(row, rows - 1.0f) - 0.5f)).rg;
      }
      return float4(sum / span, 0.0f, 1.0f);
    }
  }}
  """.trimIndent()

private val HALVE =
  """
  extern "C" { namespace coreimage {
    [[stitchable]] float4 $SHUTTER_HALVE(sampler lumas, destination dest) {
      return float4(readAt(lumas, dest.coord() * 2.0f).rg, 0.0f, 1.0f);
    }
  }}
  """.trimIndent()

private val WINDOW =
  with(MotionFigures) {
    """
    constant int windowRadius = $WINDOW_RADIUS;
    constant int windowSide = 2 * windowRadius + 1;
    constant int windowCells = windowSide * windowSide;
    static float2 windowOffset(int index) {
      return float2(index % windowSide - windowRadius, index / windowSide - windowRadius);
    }
    static float errorOf(float after, float before) {
      return min(abs(after - before), ${ERROR_CAP.metal()}) / float(windowCells);
    }
    """.trimIndent() + "\n"
  }

private fun searchMetal(pass: Int): String {
  val search = MotionFigures.SEARCHES[pass]
  val last = MotionFigures.SEARCHES.getOrNull(pass - 1)
  val field = if (last == null) "" else "sampler field, "
  return WINDOW +
    """
    ${startMetal(search, last)}
    extern "C" { namespace coreimage {
      [[stitchable]] float4 ${shutterSearch(
      pass,
    )}(sampler lumas, ${field}float2 size, destination dest) {
        const int radius = ${search.radius};
        const int side = 2 * radius + 1;
        float shown[windowCells];
        float2 from[windowCells];
        float2 start = float2(0.0f);
        for (int i = 0; i < windowCells; i++) {
          float2 at = within(dest.coord() + windowOffset(i), size);
          float2 moved = startOf(${if (last == null) "" else "field, "}at, size);
          if (i == windowCells / 2) start = moved;
          shown[i] = readAt(lumas, at).r;
          from[i] = at - moved;
        }
        float costs[side * side];
        int best = 0;
        for (int candidate = 0; candidate < side * side; candidate++) {
          float2 by = float2(candidate % side - radius, candidate / side - radius) * ${search.step.metal()};
          float cost = ${search.pull.metal()} * length(by);
          for (int i = 0; i < windowCells; i++) {
            cost += errorOf(shown[i], readAt(lumas, within(from[i] - by, size)).g);
          }
          costs[candidate] = cost;
          if (cost < costs[best]) best = candidate;
        }
        int2 found = int2(best % side, best / side);
        float weights = 0.0f;
        float2 sum = float2(0.0f);
        for (int row = max(found.y - 1, 0); row <= min(found.y + 1, side - 1); row++) {
          for (int column = max(found.x - 1, 0); column <= min(found.x + 1, side - 1); column++) {
            float weight = exp((costs[best] - costs[row * side + column]) / ${MotionFigures.SOFTNESS.metal()});
            weights += weight;
            sum += weight * float2(column - radius, row - radius) * ${search.step.metal()};
          }
        }
        return float4(start + sum / weights, 0.0f, 1.0f);
      }
    }}
    """.trimIndent()
}

private fun startMetal(
  search: MotionSearch,
  last: MotionSearch?,
): String =
  when {
    last == null -> {
      "static float2 startOf(float2 at, float2 size) { return float2(0.0f); }"
    }
    last.level == search.level -> {
      "static float2 startOf(coreimage::sampler field, float2 at, float2 size) { return readAt(field, at).rg; }"
    }
    else -> {
      "static float2 startOf(coreimage::sampler field, float2 at, float2 size) " +
        "{ return readAt(field, within(at / 2.0f, size / 2.0f)).rg * 2.0f; }"
    }
  }

private val ERRORS =
  WINDOW +
    """
    extern "C" { namespace coreimage {
      [[stitchable]] float4 $SHUTTER_ERRORS(
        sampler lumas, sampler field, float2 size, destination dest
      ) {
        const int detail = ${MotionFigures.DETAIL_RADIUS};
        const int detailCells = (2 * detail + 1) * (2 * detail + 1);
        const int reach = windowRadius + detail;
        const int side = 2 * reach + 1;
        float2 differences[side * side];
        for (int i = 0; i < side * side; i++) {
          float2 at = within(dest.coord() + float2(i % side - reach, i / side - reach), size);
          float2 still = readAt(lumas, at).rg;
          float moved = readAt(lumas, within(at - readAt(field, at).rg, size)).g;
          differences[i] = still.r - float2(still.g, moved);
        }
        float unmoved = 0.0f;
        float matched = 0.0f;
        for (int i = 0; i < windowCells; i++) {
          float2 at = within(dest.coord() + windowOffset(i), size);
          float2 sum = float2(0.0f);
          for (int row = -detail; row <= detail; row++) {
            for (int column = -detail; column <= detail; column++) {
              int2 near = int2(round(within(at + float2(column, row), size) - dest.coord())) + reach;
              sum += differences[near.y * side + near.x] / float(detailCells);
            }
          }
          unmoved += errorOf(sum.x, 0.0f);
          matched += errorOf(sum.y, 0.0f);
        }
        return float4(unmoved, matched, 0.0f, 1.0f);
      }
    }}
    """.trimIndent()

private val CUT =
  with(MotionFigures) {
    """
    extern "C" { namespace coreimage {
      [[stitchable]] float4 $SHUTTER_CUT(sampler errors, float2 size, destination dest) {
        const int stride = $CUT_STRIDE;
        float2 sum = float2(0.0f);
        float count = 0.0f;
        for (int row = stride / 2; row < int(size.y); row += stride) {
          for (int column = stride / 2; column < int(size.x); column += stride) {
            sum += readAt(errors, float2(column, row) + 0.5f).rg;
            count += 1.0f;
          }
        }
        float kept = 1.0f;
        if (sum.x > 0.0f) {
          kept = 1.0f - (1.0f - leftOf(sum.y / count, ${CUT_MATCH.metal()})) *
            (1.0f - leftOf(sum.y / sum.x, ${CUT_GAIN.metal()}));
        }
        return float4(kept, 0.0f, 0.0f, 1.0f);
      }
    }}
    """.trimIndent()
  }

private val MOTION =
  with(MotionFigures) {
    """
    extern "C" { namespace coreimage {
      [[stitchable]] float4 $SHUTTER_MOTION(
        sampler field, sampler errors, sampler kept, float2 size, destination dest
      ) {
        const int radius = $SMOOTH_RADIUS;
        const float cells = float((2 * radius + 1) * (2 * radius + 1));
        float2 sum = float2(0.0f);
        for (int row = -radius; row <= radius; row++) {
          for (int column = -radius; column <= radius; column++) {
            float2 at = within(dest.coord() + float2(column, row), size);
            float2 error = readAt(errors, at).rg;
            float trust = leftOf(error.y, ${POOR_MATCH.metal()}) *
              leftOf(error.y / (error.x + ${GAIN_FLOOR.metal()}), ${POOR_GAIN.metal()});
            sum += trust * readAt(field, at).rg;
          }
        }
        return float4(sum / cells * readAt(kept, float2(0.5f)).r / size, 0.0f, 1.0f);
      }
    }}
    """.trimIndent()
  }

private val BLUR =
  """
  extern "C" { namespace coreimage {
    [[stitchable]] float4 $SHUTTER_BLUR(
      sampler frame, sampler motion, float4 box, float2 size, float scale, destination dest
    ) {
      const int taps = $SHUTTER_TAPS;
      float2 to = dest.coord();
      float2 part = (to - box.xy) / box.zw;
      float2 moved = readAt(motion, within(float2(part.x, 1.0f - part.y) * size, size)).rg * box.zw * scale;
      float2 travel = float2(moved.x, -moved.y);
      if (travel.x == 0.0f && travel.y == 0.0f) return readAt(frame, to);
      float4 sum = float4(0.0f);
      for (int tap = 0; tap < taps; tap++) {
        float along = float(tap) / float(taps - 1) - 0.5f;
        sum += readAt(frame, box.xy + within(to - box.xy + travel * along, box.zw));
      }
      return sum / float(taps);
    }
  }}
  """.trimIndent()

private fun ClosedFloatingPointRange<Float>.metal(): String = "float2(${start.metal()}, ${endInclusive.metal()})"

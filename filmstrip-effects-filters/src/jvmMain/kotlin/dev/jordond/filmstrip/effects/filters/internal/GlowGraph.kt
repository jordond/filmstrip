package dev.jordond.filmstrip.effects.filters.internal

import dev.jordond.filmstrip.color.BlurPlan
import dev.jordond.filmstrip.effect.FilterBranch
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effects.spatial.SpatialBlurGraph
import dev.jordond.filmstrip.geometry.Size

internal const val RGB_FORMAT = "gbrap"

internal const val WIDE_FORMAT = "gbrap16le"
internal const val WIDE_FULL_SCALE = 65280

internal object GlowGraph {
  fun light(
    plan: BlurPlan,
    frame: Size,
    response: FilterNode,
    reads: String,
    writes: String,
  ): List<FilterBranch> {
    val light =
      SpatialBlurGraph.boxedDown(plan, plan, frame, RGB_FORMAT) +
        response +
        SpatialBlurGraph.blurredUp(plan, plan, frame, WIDE_FORMAT, COLOUR_PLANES)
    return listOf(
      FilterBranch(listOf(reads), emptyList(), listOf("weighedlight", "weighedcover")),
      FilterBranch(listOf("weighedcover"), listOf(ALPHA_ON_EVERY_PLANE), listOf("weighedalpha")),
      FilterBranch(listOf("weighedlight", "weighedalpha"), listOf(PREMULTIPLIED), listOf("weighed")),
      FilterBranch(listOf("weighed"), light, listOf(writes)),
    )
  }

  fun screened(
    reads: String,
    mask: String,
    toMask: List<FilterNode>,
    after: List<FilterNode>,
    writes: String,
  ): List<FilterBranch> {
    val full = FilterNode("lutrgb", "r" to "$WIDE_FULL_SCALE", "g" to "$WIDE_FULL_SCALE", "b" to "$WIDE_FULL_SCALE")
    val merge = FilterNode("maskedmerge", "planes" to "$COLOUR_PLANES")
    return listOf(
      FilterBranch(listOf(reads), emptyList(), listOf("screenUnder", "screenFullIn")),
      FilterBranch(listOf("screenFullIn"), listOf(full), listOf("screenFull")),
      FilterBranch(listOf(mask), toMask, listOf("screenMask")),
      FilterBranch(listOf("screenUnder", "screenFull", "screenMask"), listOf(merge) + after, listOf(writes)),
    )
  }

  fun maskOf(gain: Double = 1.0): FilterNode {
    val scale = "${gain * MASK_GAIN}"
    return FilterNode("colorchannelmixer", "rr" to scale, "gg" to scale, "bb" to scale)
  }

  private const val MASK_GAIN = 65536.0 / WIDE_FULL_SCALE
  private const val COLOUR_PLANES = 7
  private const val RGBA_PLANES = 4

  private const val WEIGHED_CODE = "floor(x*y/255+0.5)"
  private val PREMULTIPLIED =
    FilterNode(
      "lut2",
      "c0" to WEIGHED_CODE,
      "c1" to WEIGHED_CODE,
      "c2" to WEIGHED_CODE,
      "c3" to "x",
    )
  private val ALPHA_ON_EVERY_PLANE =
    FilterNode(
      "mergeplanes",
      *(0 until RGBA_PLANES).flatMap { listOf("map${it}s" to "0", "map${it}p" to "${RGBA_PLANES - 1}") }.toTypedArray(),
      "format" to RGB_FORMAT,
    )
}

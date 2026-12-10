package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import kotlin.math.abs

/**
 * The share of a layer pixel mixed over what is beneath it, for a layer at [opacity] and a pixel of straight [alpha].
 *
 * Every backend mixes a layer pixel by this weight through [dissolvedCode], so a translucent layer over a translucent
 * source lands on the same code everywhere.
 */
@InternalFilmstripApi
public fun layerWeightOf(
  opacity: Float,
  alpha: Double = 1.0,
): Double = opacity.toDouble() * alpha

/**
 * Which side of a layer clip a transition edge sits on.
 */
@InternalFilmstripApi
public enum class LayerEdgeSense {
  /**
   * The layer clip appears from beneath.
   */
  @InternalFilmstripApi
  In,

  /**
   * The layer clip leaves toward what is beneath.
   */
  @InternalFilmstripApi
  Out,
}

/**
 * The weight of a layer pixel on an edge with [kind], at [progress], the share of the later side.
 *
 * A dissolve scales the layer's [opacity] by [progress] on an in edge and by the rest of it on an out edge, where the
 * later side is the one beneath. Every other kind keeps [opacity] because its geometry decides what shows.
 */
@InternalFilmstripApi
public fun layerEdgeWeightOf(
  opacity: Double,
  kind: TransitionKind,
  sense: LayerEdgeSense,
  progress: Double,
): Double =
  when (kind) {
    TransitionKind.Dissolve -> opacity * if (sense == LayerEdgeSense.In) progress else 1.0 - progress
    is TransitionKind.Wipe, is TransitionKind.Slide, is TransitionKind.Push -> opacity
    else -> error("A layer edge has no weight for $kind")
  }

/**
 * The part of a layer's rect an edge shows, along the axis the edge moves on.
 *
 * Every backend draws the edge from these three numbers, so none of them re-derives which side an edge starts from or
 * how a slide splits. The axis is the width for an edge from the start or end and the height for one from the top or
 * bottom. All three count pixels from the rect's own near side.
 *
 * @property start The first pixel of the rect the layer shows.
 * @property length How many pixels the layer shows, from [start].
 * @property shift How far the layer's picture is carried along the axis, negative toward the start or top. A wipe
 *   never carries it and a slide or push carries it by the amount that leaves [length] showing.
 */
@InternalFilmstripApi
public data class LayerEdgeSpan(
  public val start: Int,
  public val length: Int,
  public val shift: Int,
) {
  /**
   * The first pixel past the layer's last shown one.
   */
  public val end: Int get() = start + length
}

/**
 * The span of a layer's rect that an edge with [kind] shows, starting from [from], at [progress], over [extentPx].
 *
 * The layer reads like any clip on a track. On an in edge it is the later side and enters from [from]. On an out edge
 * what is beneath is the later side and enters from [from], so a wipe covers the layer from that side and a slide or
 * push carries the layer away from it. A push draws a layer as a slide does, since what is beneath belongs to another
 * track and does not move.
 */
@InternalFilmstripApi
public fun layerEdgeSpanOf(
  kind: TransitionKind,
  from: TransitionEdge,
  sense: LayerEdgeSense,
  progress: Double,
  extentPx: Int,
): LayerEdgeSpan {
  val fromNear = from == TransitionEdge.Start || from == TransitionEdge.Top
  return when (kind) {
    is TransitionKind.Wipe -> {
      val swept = wipeEdgePx(progress, extentPx)
      val length = if (sense == LayerEdgeSense.In) swept else extentPx - swept
      val onNear = fromNear == (sense == LayerEdgeSense.In)
      LayerEdgeSpan(if (onNear) 0 else extentPx - length, length, 0)
    }
    is TransitionKind.Slide, is TransitionKind.Push -> {
      val moved = slideOffsetPx(progress, extentPx)
      val shift =
        if (sense == LayerEdgeSense.In) {
          (extentPx - moved).let { if (fromNear) -it else it }
        } else {
          if (fromNear) moved else -moved
        }
      LayerEdgeSpan(maxOf(0, shift), extentPx - abs(shift), shift)
    }
    else -> {
      error("A layer edge has no span for $kind")
    }
  }
}

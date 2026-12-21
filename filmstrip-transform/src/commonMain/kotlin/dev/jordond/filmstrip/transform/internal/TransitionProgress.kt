package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.color.nitsFromSignal
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.signalFromTenBitCodes
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.motion.Easing
import kotlin.math.floor

/**
 * The share of the later side a transition shows at output [slot].
 *
 * With `n` slots in the window and [slot] the `k`th of them, counting from zero, the share is the [easing] paced
 * `(k + 1) / n`, so the last slot shows the later side alone. It is zero before the window and one after it. The later
 * side is the clip for a `transitionIn` and the partner for a `transitionOut`.
 */
@InternalFilmstripApi
public fun transitionProgressAt(
  slot: Long,
  slots: LongRange,
  easing: Easing,
): Double {
  if (slot < slots.first) return 0.0
  if (slot > slots.last) return 1.0
  val count = slots.last - slots.first + 1
  return easing.paced((slot - slots.first + 1).toDouble() / count)
}

/**
 * How far a wipe's edge has swept at [progress], in whole output pixels from the side it starts from.
 *
 * [progress] is the later side's share from [transitionProgressAt] and [extentPx] the output width for a wipe from the
 * start or end, or its height from the top or bottom. The pixels nearer the starting side than the edge show the later
 * side and the rest the earlier one. The edge is rounded to the nearest whole pixel here, a half rounding up.
 */
@InternalFilmstripApi
public fun wipeEdgePx(
  progress: Double,
  extentPx: Int,
): Int = floor(progress * extentPx + 0.5).toInt()

/**
 * How far a slide or a push has carried the later side in at [progress], in whole output pixels.
 *
 * [progress] and [extentPx] read as for [wipeEdgePx], and the result is the same pixel, so the later side's leading
 * edge sits where a wipe's edge would. A push moves the earlier side the same distance, leaving [extentPx] minus this
 * of it on screen.
 */
@InternalFilmstripApi
public fun slideOffsetPx(
  progress: Double,
  extentPx: Int,
): Int = wipeEdgePx(progress, extentPx)

/**
 * The code a mix of [from] and [to] lands on at [progress], the share of [to].
 *
 * Every backend mixes each channel through this, in the domain its frames are stored in, so the rounding is the same
 * everywhere.
 */
@InternalFilmstripApi
public fun dissolvedCode(
  from: Int,
  to: Int,
  progress: Double,
): Int = floor(from + (to - from) * progress + 0.5).toInt()

/**
 * The ten-bit codes a mix of [from] and [to] lands on at [progress], the share of [to], on a kept HDR grade.
 *
 * [from] and [to] each hold luma, Cb and Cr as a BT.2020 frame on [transfer] stores them. Both are decoded to linear
 * display light, mixed there with [progress] weighting [to], and encoded back to codes through the same functions an
 * overlay on that grade lands through, so a transition and a translucent layer over the same two colors agree.
 *
 * @return Luma, Cb and Cr in that order.
 */
@InternalFilmstripApi
public fun dissolvedHdrCodes(
  from: IntArray,
  to: IntArray,
  progress: Double,
  transfer: HdrTransfer,
): IntArray {
  val earlier = transfer.nitsFromSignal(signalFromTenBitCodes(from[0], from[1], from[2]))
  val later = transfer.nitsFromSignal(signalFromTenBitCodes(to[0], to[1], to[2]))
  val share = progress.toFloat()
  val mixed = FloatArray(3) { share * later[it] + (1f - share) * earlier[it] }
  return tenBitCodesFromSignal(transfer.signalFromNits(mixed))
}

/**
 * How many codes a mix made in R'G'B' may sit from the same mix made in Y'CbCr.
 *
 * It is the limit of a backend that mixes in its R'G'B' target against one that mixes in the planes of its own frames.
 */
@InternalFilmstripApi
public val MIX_DOMAIN_CODES: Int = 1

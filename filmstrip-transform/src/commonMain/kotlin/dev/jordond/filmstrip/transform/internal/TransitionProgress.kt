package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.InternalFilmstripApi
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
 * How many codes a mix made in R'G'B' may sit from the same mix made in Y'CbCr.
 *
 * It is the limit of a backend that mixes in its R'G'B' target against one that mixes in the planes of its own frames.
 */
@InternalFilmstripApi
public val MIX_DOMAIN_CODES: Int = 1

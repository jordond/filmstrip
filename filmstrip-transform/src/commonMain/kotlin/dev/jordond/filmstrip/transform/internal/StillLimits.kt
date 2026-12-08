package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.AdjustmentKind

/**
 * Turns the limits a backend met while decoding stills into the adjustments an export reports.
 *
 * Limits with the same message are reported once.
 */
@InternalFilmstripApi
public fun Collection<Degradation>.stillLimitAdjustments(): List<Adjustment> =
  map { it.message }
    .distinct()
    .map { Adjustment(AdjustmentKind.EffectApproximated, STILL_IMAGE, APPROXIMATED, it) }

private const val STILL_IMAGE = "still image"

private const val APPROXIMATED = "approximated"

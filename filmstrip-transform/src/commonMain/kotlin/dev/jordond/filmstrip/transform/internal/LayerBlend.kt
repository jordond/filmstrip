package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.InternalFilmstripApi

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

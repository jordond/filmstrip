package dev.jordond.filmstrip.effects.filters.film

import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effects.filters.internal.WIDE_FULL_SCALE

internal object FilmToneExpressions {
  fun fade(
    params: FilmParams,
    wide: Boolean,
  ): FilterNode {
    val full = if (wide) WIDE_FULL_SCALE else FULL_SCALE
    val rounding = if (wide) "" else "0.5+"
    val faded = { channel: Int ->
      "clip(${rounding}val*${fadeScale(params, channel)}+${fadeLift(params, channel, full)},0,$full)"
    }
    return FilterNode("lutrgb", "r" to faded(RED), "g" to faded(GREEN), "b" to faded(BLUE))
  }

  fun fadeScale(
    params: FilmParams,
    channel: Int,
  ): Double = FilmTone.fadeScale(channel, params.fade)

  fun fadeLift(
    params: FilmParams,
    channel: Int,
    full: Int,
  ): Double = FilmTone.fadeLift(channel, params.fade) * full
}

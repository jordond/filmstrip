package dev.jordond.filmstrip.motion

import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * Writes this curve as an ffmpeg expression over [progress].
 *
 * The expression lands on the same figure as [Easing.paced] taking a [Double], for a [progress] already held to
 * `0..1`. A backend that evaluates a paced effect inside a filter reads the curve from here so it writes it once.
 *
 * @param progress The travel so far, as a number or an expression, between 0 and 1.
 * @return An expression that evaluates to the eased fraction of the travel.
 */
@InternalFilmstripApi
public fun Easing.pacedExpression(progress: String): String =
  when (this) {
    Easing.Linear -> progress
    Easing.EaseIn -> "($progress*$progress)"
    Easing.EaseOut -> "($progress*(2-$progress))"
    Easing.EaseInOut -> "if(lt($progress,0.5),2*$progress*$progress,(4-2*$progress)*$progress-1)"
  }

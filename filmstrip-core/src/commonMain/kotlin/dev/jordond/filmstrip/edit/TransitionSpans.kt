package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.InternalFilmstripApi
import kotlin.time.Duration

/**
 * How much of a clip a [transition] plays over, on the side it sits on.
 *
 * A dissolve, a wipe, a slide and a push play over their whole duration and a fade through a colour over half of it.
 * A clip reads this for its `transitionIn` as its lead and for its `transitionOut` as its tail. No transition is zero.
 */
@InternalFilmstripApi
@OptIn(ExperimentalFilmstripApi::class)
public fun transitionLeadOf(transition: Transition?): Duration =
  when (val kind = transition?.kind) {
    null -> Duration.ZERO
    is TransitionKind.Dissolve,
    is TransitionKind.Wipe,
    is TransitionKind.Slide,
    is TransitionKind.Push,
    -> transition.duration
    is TransitionKind.FadeThrough -> transition.duration / 2
    else -> error("No lead for transition kind $kind.")
  }

/**
 * How much earlier each clip of a track opens, one entry per entry of [transitions].
 *
 * [transitions] holds each clip's `transitionIn` in order. The first clip has nothing before it, so its entry is zero
 * unless the track is [looping], where the first clip's transition joins the last clip to it and counts.
 */
@InternalFilmstripApi
public fun overlapsOf(
  transitions: List<Transition?>,
  looping: Boolean,
): List<Duration> =
  transitions.mapIndexed { index, transition ->
    if (index == 0 && !looping) Duration.ZERO else transition?.overlap ?: Duration.ZERO
  }

/**
 * Where each clip opens, counted from the track's own start.
 *
 * The first clip opens at zero. Each later one opens where the one before it ends, less its own entry of [overlaps].
 * [lengths] and [overlaps] hold one entry per clip.
 */
@InternalFilmstripApi
public fun clipOffsetsOf(
  lengths: List<Duration>,
  overlaps: List<Duration>,
): List<Duration> {
  require(lengths.size == overlaps.size) {
    "Each clip has a length and an overlap, got ${lengths.size} and ${overlaps.size}."
  }
  val offsets = ArrayList<Duration>(lengths.size)
  var opening = Duration.ZERO
  lengths.indices.forEach { index ->
    if (index > 0) opening += lengths[index - 1] - overlaps[index]
    offsets += opening
  }
  return offsets
}

package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.FrameRate
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The rate as a number a filter expression reads, `30` for a whole rate and `30000/1001` for any other.
 *
 * Every tool that takes a rational rate as text reads this form, ffmpeg's filters among them.
 */
@InternalFilmstripApi
public val FrameRate.ratioText: String
  get() = if (denominator == 1) "$numerator" else "$numerator/$denominator"

/**
 * One frame's length in seconds as a number a filter expression reads, `1/30` or `1001/30000`.
 *
 * The time base a stream counted in whole frames runs on.
 */
@InternalFilmstripApi
public val FrameRate.periodText: String
  get() = "$denominator/$numerator"

/**
 * One frame's length at this rate, to the nanosecond.
 *
 * For a check that asks whether two times sit within a frame of each other. A slot's own time comes from the frame
 * grid.
 */
@InternalFilmstripApi
public val FrameRate.period: Duration
  get() = 1.seconds * denominator / numerator

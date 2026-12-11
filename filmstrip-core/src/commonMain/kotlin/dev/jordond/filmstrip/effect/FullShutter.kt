package dev.jordond.filmstrip.effect

import dev.jordond.filmstrip.InternalFilmstripApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * How long a home video camera's shutter stays open, which is how far one frame smears along its motion at full
 * strength. It is also the least time between a frame and the one its motion is measured from.
 */
@InternalFilmstripApi
public val FULL_SHUTTER: Duration = 1.seconds / 60

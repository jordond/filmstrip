package dev.jordond.filmstrip.sample

import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

public fun Float.asSeconds(): Duration = (this * MILLIS_PER_SECOND).roundToLong().milliseconds

private const val MILLIS_PER_SECOND = 1000f

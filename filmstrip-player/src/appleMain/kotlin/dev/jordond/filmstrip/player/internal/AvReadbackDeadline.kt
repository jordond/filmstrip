package dev.jordond.filmstrip.player.internal

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal val AV_READBACK_DEADLINE: Duration = 5.seconds

internal fun stalledReadbackMessage(
  position: Duration,
  deadline: Duration,
): String = "The frame generator gave no frame at $position within $deadline, twice, so the readback failed."

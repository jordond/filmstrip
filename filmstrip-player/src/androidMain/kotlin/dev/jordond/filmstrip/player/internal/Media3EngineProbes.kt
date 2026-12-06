package dev.jordond.filmstrip.player.internal

import androidx.media3.common.C
import dev.jordond.filmstrip.player.SeekAccuracy
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal val Media3PlayerEngine.lastSeekAccuracy: SeekAccuracy get() = seeks.lastAccuracy

internal val Media3PlayerEngine.platformDuration: Duration?
  get() = status.platformDurationMs.takeIf { it != C.TIME_UNSET }?.milliseconds

internal val Media3PlayerEngine.platformPosition: Duration get() = status.platformPositionMs.milliseconds

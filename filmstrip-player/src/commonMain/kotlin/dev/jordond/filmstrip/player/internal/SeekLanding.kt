package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlin.time.Duration

internal val ResolvedComposition.frameRate: FrameRate
  get() = output.frameRate

internal fun ResolvedComposition.seekLandingOf(at: Duration): Duration = seekLandingOf(at, duration, frameRate)

internal fun ResolvedComposition.frameStepLanding(
  from: Duration,
  frames: Int,
): Duration? = frameStepLanding(from, frames, duration, frameRate)

package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.effect.PreviewClock
import kotlin.time.Duration
import kotlin.time.TimeSource

internal class MonotonicPreviewClock(
  source: TimeSource = TimeSource.Monotonic,
) : PreviewClock {
  private val built = source.markNow()

  override fun now(): Duration = built.elapsedNow()
}

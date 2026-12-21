package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.geometry.Size
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal fun Duration.toMediaMs(): Long = inWholeMilliseconds

internal enum class LoadCost {
  Nothing,

  Parameters,

  Rebuild,
}

internal fun loadCostFor(
  change: CompositionDiff,
  hasGraph: Boolean,
  swap: () -> Boolean,
): LoadCost =
  when {
    !hasGraph -> LoadCost.Rebuild
    change == CompositionDiff.Equal -> LoadCost.Nothing
    change == CompositionDiff.ParametersOnly && swap() -> LoadCost.Parameters
    else -> LoadCost.Rebuild
  }

internal enum class SurfaceChange {
  Shape,

  Handed,

  Lost,
}

internal enum class SurfaceResize {
  Leave,

  Reapply,

  Redraw,

  Represent,
}

internal fun surfaceChangeAction(
  hasGraph: Boolean,
  change: SurfaceChange,
  playing: Boolean,
): SurfaceResize =
  when (change) {
    SurfaceChange.Lost -> {
      if (hasGraph && !playing) SurfaceResize.Represent else SurfaceResize.Leave
    }
    SurfaceChange.Handed -> {
      when {
        !hasGraph -> SurfaceResize.Reapply
        playing -> SurfaceResize.Redraw
        else -> SurfaceResize.Represent
      }
    }
    SurfaceChange.Shape -> {
      if (hasGraph) SurfaceResize.Redraw else SurfaceResize.Reapply
    }
  }

internal fun attachSeeksBack(
  drawnBefore: Boolean,
  hasGraph: Boolean,
  playing: Boolean,
): Boolean = drawnBefore && hasGraph && !playing

internal fun seekNudgeMs(positionMs: Long): Long =
  if (positionMs >= SEEK_NUDGE_MS) positionMs - SEEK_NUDGE_MS else positionMs + SEEK_NUDGE_MS

internal const val SEEK_NUDGE_MS = 2L

internal val KEY_REACH_SLACK: Duration = 1.milliseconds

internal val FRAME_TIMEOUT_WINDOW: Duration = 30.seconds

internal const val PRIMARY_TRACK = 0

internal fun keySeekReach(
  mediaAt: Duration,
  keyRead: Duration,
  sourceSpan: (from: Duration, to: Duration) -> Duration,
): Duration? =
  if (keyRead > mediaAt) sourceSpan(mediaAt - KEY_REACH_SLACK, keyRead).takeIf { it > Duration.ZERO } else null

internal class Media3SeekNudge {
  private var passedMs: List<Long> = emptyList()

  fun through(positionsMs: List<Long>) {
    passedMs = positionsMs
  }

  fun landsOn(positionMs: Long): Boolean {
    if (positionMs in passedMs) return false
    passedMs = emptyList()
    return true
  }
}

internal fun seekGoesThroughNudge(
  fresh: Boolean,
  skipped: Boolean,
  playing: Boolean,
  scrubbing: Boolean,
  resting: Boolean,
): Boolean = fresh || (!skipped && !playing && (!scrubbing || resting))

internal fun previewBufferChange(
  current: Size?,
  rendered: Size,
): Size? =
  when {
    rendered.width <= 0 || rendered.height <= 0 -> null
    rendered == current -> null
    else -> rendered
  }

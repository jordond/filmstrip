package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.SeekAccuracy
import kotlin.time.Duration

@Suppress("SameReturnValue")
internal fun clampedAccuracy(requested: SeekAccuracy): SeekAccuracy =
  when (requested) {
    SeekAccuracy.Exact -> SeekAccuracy.Exact
    SeekAccuracy.Nearest -> SeekAccuracy.Exact
  }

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

internal fun seekNudgeMs(positionMs: Long): Long =
  if (positionMs >= SEEK_NUDGE_MS) positionMs - SEEK_NUDGE_MS else positionMs + SEEK_NUDGE_MS

internal const val SEEK_NUDGE_MS = 2L

internal class Media3SeekNudge {
  private var nudgedMs = NO_NUDGE

  fun through(
    nudged: Boolean,
    positionMs: Long,
  ): Long? {
    nudgedMs = if (nudged) seekNudgeMs(positionMs) else NO_NUDGE
    return nudgedMs.takeIf { nudged }
  }

  fun landsOn(positionMs: Long): Boolean {
    if (positionMs == nudgedMs) return false
    nudgedMs = NO_NUDGE
    return true
  }
}

private const val NO_NUDGE = Long.MIN_VALUE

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

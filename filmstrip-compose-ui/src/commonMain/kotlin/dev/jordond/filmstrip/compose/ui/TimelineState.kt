package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Where the timeline sits, and the geometry that follows from it.
 *
 * [scale] and [grid] are derived from [zoom] and follow it wherever it moves, so a zoom change is enough to move the
 * ruler, the strip and every overlay reading them without rebuilding this holder. [listState] is the strip's own scroll
 * state, and [scrollPx] turns it into the content pixel offset the ruler and the overlays place themselves against.
 *
 * A fitting state reads the strip's width from [listState] and fits the whole duration into it, at once for the first
 * width and after it has held for a moment for every later one. [zoomTo] and its neighbours hand the zoom to the user,
 * and it stays where they put it from then on.
 *
 * Built by [rememberTimelineState].
 *
 * @property listState The strip's scroll state.
 */
@Stable
public class TimelineState internal constructor(
  public val listState: LazyListState,
  private val duration: Duration,
  private val tileWidthPx: Int,
  initialZoom: TimelineZoom?,
) {
  private var followsViewport: Boolean by mutableStateOf(initialZoom == null)

  private var fittedWidthPx: Int by mutableIntStateOf(0)

  /**
   * How far in the timeline is drawn.
   */
  public var zoom: TimelineZoom by mutableStateOf(
    initialZoom ?: TimelineZoom.fitting(
      duration,
      listState.layoutInfo.viewportSize.width
        .toFloat(),
    ),
  )
    internal set

  /**
   * The time to pixel mapping at [zoom].
   */
  public val scale: TimelineScale by derivedStateOf { zoom.scaleFor(duration) }

  /**
   * Which source times the strip's tiles sit at, at [scale].
   *
   * A state that fits its viewport holds an empty grid until it has seen the strip's width, so the first tiles a strip
   * asks for are the fitted ones.
   */
  public val grid: StripGrid by derivedStateOf {
    StripGrid(scale, if (followsViewport && fittedWidthPx <= 0) 0 else tileWidthPx)
  }

  /**
   * How far the strip has scrolled, in content pixels.
   */
  public fun scrollPx(): Float = listState.stripScrollPx(grid)

  /**
   * Moves to [zoom], holding the timeline time under [focusViewportPx] still.
   *
   * The time under the focal point is read at the current [scale] before the ladder moves, and the strip is then
   * scrolled so that same time sits under [focusViewportPx] again at the new one. Without this a step doubles or halves
   * the content width and slides whatever the caller was looking at off screen.
   *
   * A state that was fitting its viewport stops when this moves [zoom], so a later viewport change leaves [zoom] where
   * this put it. A move to the zoom already set keeps the fit, such as [zoomOut] at the bottom of the ladder. The
   * [zoomIn] and [zoomOut] neighbours go through this too.
   *
   * @param zoom The step to move to.
   * @param focusViewportPx The viewport x to hold still, such as a pinch's focal point.
   */
  public suspend fun zoomTo(
    zoom: TimelineZoom,
    focusViewportPx: Float,
  ) {
    val focusTime = scale.timeAt(scrollPx() + focusViewportPx)
    if (zoom != this.zoom) followsViewport = false
    this.zoom = zoom
    listState.scrollStripTo(grid, scale.xOf(focusTime) - focusViewportPx)
  }

  /**
   * Moves one step in on the ladder, holding the timeline time under [focusViewportPx] still.
   *
   * @param focusViewportPx The viewport x to hold still.
   */
  public suspend fun zoomIn(focusViewportPx: Float) {
    zoomTo(zoom.zoomedIn(), focusViewportPx)
  }

  /**
   * Moves one step out on the ladder, holding the timeline time under [focusViewportPx] still.
   *
   * @param focusViewportPx The viewport x to hold still.
   */
  public suspend fun zoomOut(focusViewportPx: Float) {
    zoomTo(zoom.zoomedOut(), focusViewportPx)
  }

  internal fun measured(widthPx: Int) {
    if (fittedWidthPx <= 0) fit(widthPx)
  }

  internal suspend fun followViewport() {
    snapshotFlow { listState.layoutInfo.viewportSize.width }
      .filter { it > 0 }
      .collectLatest { width ->
        if (fittedWidthPx > 0) delay(REFIT_SETTLE)
        fit(width)
      }
  }

  private fun fit(widthPx: Int) {
    if (widthPx <= 0 || !followsViewport) return
    fittedWidthPx = widthPx
    zoom = TimelineZoom.fitting(duration, widthPx.toFloat())
  }
}

/**
 * Remembers a [TimelineState] over [duration] that fits the whole of it into the strip's width.
 *
 * The first width the strip is laid out at fits at once, and a later one refits once it has held for a moment, so the
 * strip fills its viewport again after a rotation or a window resize. A width still changing keeps the zoom and the
 * tile positions it has, along with the frames decoded for them. A duration too long for the bottom of the ladder
 * stays there and scrolls instead. Once [TimelineState.zoomTo] or a zoom gesture moves the zoom it stays where it was
 * put, and the viewport no longer refits it.
 *
 * The holder is rebuilt when [listState], [duration] or [tileWidth] change. [listState] stays the same instance across
 * a rebuild, so the strip's scroll position survives it, and the new holder fits the width the strip already has.
 *
 * @param duration How much source time the timeline covers. With a source offset this is the whole source the tiles
 * cover rather than the shorter run the player reports.
 * @param tileWidth How wide one tile is drawn, which is what sets how many there are.
 * @param listState The strip's scroll state.
 * @return State keyed to [listState], [duration] and [tileWidth].
 */
@Composable
public fun rememberTimelineState(
  duration: Duration,
  tileWidth: Dp = TimelineDefaults.TileWidth,
  listState: LazyListState = rememberLazyListState(),
): TimelineState {
  val tileWidthPx = with(LocalDensity.current) { tileWidth.roundToPx() }
  val state = remember(listState, duration, tileWidthPx) { TimelineState(listState, duration, tileWidthPx, null) }
  LaunchedEffect(state) { state.followViewport() }
  return state
}

/**
 * Remembers a [TimelineState] over [duration] that starts at [initialZoom] and never refits.
 *
 * The zoom moves only through [TimelineState.zoomTo], its neighbours and the timeline's zoom gestures, so a host that
 * wants a fixed scale keeps it whatever the viewport does. [initialZoom] is read when the holder is built and not
 * after.
 *
 * The holder is rebuilt when [listState], [duration] or [tileWidth] change, and starts again at [initialZoom].
 *
 * @param duration How much source time the timeline covers.
 * @param initialZoom How far in the timeline is drawn when the holder is built.
 * @param tileWidth How wide one tile is drawn, which is what sets how many there are.
 * @param listState The strip's scroll state.
 * @return State keyed to [listState], [duration] and [tileWidth].
 */
@Composable
public fun rememberTimelineState(
  duration: Duration,
  initialZoom: TimelineZoom,
  tileWidth: Dp = TimelineDefaults.TileWidth,
  listState: LazyListState = rememberLazyListState(),
): TimelineState {
  val tileWidthPx = with(LocalDensity.current) { tileWidth.roundToPx() }
  return remember(listState, duration, tileWidthPx) { TimelineState(listState, duration, tileWidthPx, initialZoom) }
}

internal val REFIT_SETTLE: Duration = 200.milliseconds

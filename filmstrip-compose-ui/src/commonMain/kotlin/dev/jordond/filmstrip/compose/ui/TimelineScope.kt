package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Stable
import dev.jordond.filmstrip.FilmstripImplementation
import kotlin.time.Duration

/**
 * What an overlay drawn over a [Timeline]'s strip is given.
 *
 * A [BoxScope], so an overlay places itself with `align` and `matchParentSize` the way it would in any box. [timeline]
 * and [follow] are the same instances the timeline is drawing itself from, so chrome drawn here steps the zoom and
 * recentres the strip directly. The scoped [TimelineRuler], [TimelinePlayhead] and [TimelineTrim] read the scale, the
 * scroll, [colors] and [sourceOffset] from here.
 *
 * A `Row` or a `Column` opened inside the overlay shadows this scope, so chrome that reads [timeline] or [follow] from
 * inside one takes them as parameters.
 *
 * ```
 * Timeline(
 *   // ...
 *   overlay = {
 *     TimelinePlayhead(position)
 *     TimelineChrome(timeline, follow, Modifier.align(Alignment.TopEnd))
 *   },
 * )
 *
 * @Composable
 * private fun TimelineChrome(
 *   timeline: TimelineState,
 *   follow: PlayheadFollow,
 *   modifier: Modifier = Modifier,
 * ) {
 *   val scope = rememberCoroutineScope()
 *   val focus = { timeline.listState.layoutInfo.viewportSize.width / 2f }
 *
 *   Row(modifier) {
 *     if (!follow.isEngaged) {
 *       IconButton(onClick = follow::engage) { Icon(Recentre, "Follow the playhead") }
 *     }
 *     IconButton(
 *       onClick = { scope.launch { timeline.zoomOut(focus()) } },
 *       enabled = timeline.zoom.step > TimelineZoom.Steps.first,
 *     ) { Icon(ZoomOut, "Zoom out") }
 *     IconButton(
 *       onClick = { scope.launch { timeline.zoomIn(focus()) } },
 *       enabled = timeline.zoom.step < TimelineZoom.Steps.last,
 *     ) { Icon(ZoomIn, "Zoom in") }
 *   }
 * }
 * ```
 *
 * @property timeline Where the timeline sits, and the geometry that follows from it.
 * @property follow Whether the strip is keeping the playhead on screen.
 * @property colors What the timeline paints with.
 * @property sourceOffset Where the player's zero sits on the timeline's clock, so
 * `timelineTime == playerTime + sourceOffset()` .
 */
@Stable
@SubclassOptInRequired(FilmstripImplementation::class)
public interface TimelineScope : BoxScope {
  public val timeline: TimelineState

  public val follow: PlayheadFollow

  public val colors: TimelineColors

  public val sourceOffset: () -> Duration
}

@OptIn(FilmstripImplementation::class)
internal class TimelineOverlay(
  boxScope: BoxScope,
  override val timeline: TimelineState,
  override val follow: PlayheadFollow,
  override val colors: TimelineColors,
  override val sourceOffset: () -> Duration,
) : TimelineScope,
  BoxScope by boxScope

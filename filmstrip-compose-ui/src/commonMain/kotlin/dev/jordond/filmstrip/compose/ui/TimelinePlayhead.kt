package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Dp
import kotlin.time.Duration

/**
 * The playhead line and its knob, drawn over the strip.
 *
 * [position] and [scrollPx] are read while drawing rather than during composition, so a playhead ticking at ten frames
 * a second costs a redraw and no recomposition. Hand it `PlayheadState.positionProvider()` rather than reading the
 * position in a composable body.
 *
 * @param position Where the playhead is.
 * @param scale What turns that into content pixels.
 * @param modifier Modifier for the playhead, which fills whatever it is placed in.
 * @param scrollPx How far the timeline has scrolled, in content pixels.
 * @param sourceOffset Where the player's zero sits on the timeline's clock, so
 * `timelineTime == playerTime + sourceOffset()` .
 * @param colors What the playhead paints with.
 * @param width How wide the line is drawn.
 * @param knobSize How wide the knob above the line is drawn.
 */
@Composable
public fun TimelinePlayhead(
  position: () -> Duration,
  scale: TimelineScale,
  modifier: Modifier = Modifier,
  scrollPx: () -> Float = { 0f },
  sourceOffset: () -> Duration = { Duration.ZERO },
  colors: TimelineColors = TimelineDefaults.colors(),
  width: Dp = TimelineDefaults.PlayheadWidth,
  knobSize: Dp = TimelineDefaults.PlayheadKnobSize,
) {
  Canvas(modifier.fillMaxSize()) {
    val lineWidth = width.toPx()
    val knob = knobSize.toPx()
    val x = scale.xOf(sourceOffset() + position()) - scrollPx()
    if (x < -knob || x > size.width + knob) return@Canvas

    drawRect(
      color = colors.playhead,
      topLeft = Offset(x - lineWidth / 2f, 0f),
      size = Size(lineWidth, size.height),
    )
    drawRect(
      color = colors.playhead,
      topLeft = Offset(x - knob / 2f, 0f),
      size = Size(knob, knob),
    )
  }
}

/**
 * A vertical line at [position] over the strip of the [Timeline] this is drawn in.
 *
 * Reads the scale, the scroll, the source offset and the colours from the [TimelineScope], so the line sits over the
 * tile showing [position] at every zoom and scroll. This is the default overlay of a [Timeline].
 *
 * @param position Where the playhead sits on the player's clock, read while drawing.
 * @param modifier Modifier for the playhead, which fills whatever it is placed in.
 * @param width How wide the line is drawn.
 * @param knobSize How wide the knob above the line is drawn.
 */
@Composable
public fun TimelineScope.TimelinePlayhead(
  position: () -> Duration,
  modifier: Modifier = Modifier,
  width: Dp = TimelineDefaults.PlayheadWidth,
  knobSize: Dp = TimelineDefaults.PlayheadKnobSize,
) {
  TimelinePlayhead(
    position = position,
    scale = timeline.scale,
    modifier = modifier,
    scrollPx = timeline::scrollPx,
    sourceOffset = sourceOffset,
    colors = colors,
    width = width,
    knobSize = knobSize,
  )
}

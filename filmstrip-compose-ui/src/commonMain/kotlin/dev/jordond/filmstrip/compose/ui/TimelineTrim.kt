package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.sourceTimeAfter
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The trim window over the strip: a scrim on what the trim leaves out, and a handle at each end.
 *
 * Controlled, so a drag reports the range it wants through [onRangeChange] and draws whatever [range] is next passed
 * back in. A caller that drops the change draws a handle that does not move.
 *
 * The range is a [TimeRange], the same half-open type `Clip.trim` takes, so what the handles produce goes straight onto
 * the edit.
 *
 * ```
 * var trimRange by remember(source) { mutableStateOf(TimeRange.from(Duration.ZERO)) }
 *
 * Box(Modifier.height(TimelineDefaults.StripHeight)) {
 *   TimelineStrip(frames = frames, grid = timeline.grid, state = timeline.listState)
 *
 *   TimelineTrim(
 *     range = trimRange,
 *     scale = timeline.scale,
 *     onRangeChange = { trimRange = it },
 *     // The same scroll the strip is at, so the handles sit over the tiles they name.
 *     scrollPx = timeline::scrollPx,
 *     constraint = TrimConstraint.MinDuration(1.seconds),
 *   )
 * }
 *
 * val composition = remember(source, trimRange) {
 *   compositionOf { clip(source) { trim(trimRange) } }
 * }
 * ```
 *
 * @param range Where the trim currently sits. An open end runs to the end of the source, and stays open while the start
 * handle moves. Dragging the end handle closes it, since that gesture is the caller naming an end.
 * @param scale What turns composition time into content pixels, and where the clip's output length comes from.
 * @param onRangeChange Called with the range a gesture asks for, already constrained.
 * @param modifier Modifier for the overlay, which fills whatever it is placed in.
 * @param scrollPx How far the timeline has scrolled, in content pixels.
 * @param constraint What the gesture is allowed to produce.
 * @param colors What the overlay paints with.
 * @param handleWidth How wide a handle is drawn.
 * @param touchSize How wide a handle answers to a finger, which is wider than it is drawn.
 * @param speed The speed the clip plays at, at one factor or along a ramp. The strip's axis is composition time and
 * [range] is source time, so a handle is drawn at the output length of its source time and a drag writes the source
 * time where it lands.
 */
@OptIn(InternalFilmstripApi::class)
@Composable
public fun TimelineTrim(
  range: TimeRange,
  scale: TimelineScale,
  onRangeChange: (TimeRange) -> Unit,
  modifier: Modifier = Modifier,
  scrollPx: () -> Float = { 0f },
  constraint: TrimConstraint = TimelineDefaults.TrimConstraint,
  colors: TimelineColors = TimelineDefaults.colors(),
  handleWidth: Dp = TimelineDefaults.HandleWidth,
  touchSize: Dp = TimelineDefaults.TouchSize,
  speed: ClipSpeed = ClipSpeed.Normal,
) {
  val duration = sourceTimeAfter(Duration.ZERO, scale.duration, speed)
  val end = range.endExclusive ?: duration

  Box(modifier.fillMaxSize()) {
    Canvas(Modifier.fillMaxSize()) {
      val offset = scrollPx()
      val startX = (scale.xOf(outputLengthOf(Duration.ZERO, range.start, speed)) - offset).coerceIn(0f, size.width)
      val endX = (scale.xOf(outputLengthOf(Duration.ZERO, end, speed)) - offset).coerceIn(0f, size.width)

      if (startX > 0f) {
        drawRect(colors.trimScrim, Offset.Zero, Size(startX, size.height))
      }
      if (endX < size.width) {
        drawRect(colors.trimScrim, Offset(endX, 0f), Size(size.width - endX, size.height))
      }
    }

    TrimHandleBar(
      time = outputLengthOf(Duration.ZERO, range.start, speed),
      handle = TrimHandle.Start,
      scale = scale,
      scrollPx = scrollPx,
      colors = colors,
      handleWidth = handleWidth,
      touchSize = touchSize,
      onDragTo = { contentX ->
        val moved = sourceTimeAfter(Duration.ZERO, scale.timeAt(contentX), speed)
        val next = constraint.constrain(TimeRange(moved, range.endExclusive), TrimHandle.Start, duration)
        onRangeChange(if (range.endExclusive == null) TimeRange.from(next.start) else next)
      },
    )

    TrimHandleBar(
      time = outputLengthOf(Duration.ZERO, end, speed),
      handle = TrimHandle.End,
      scale = scale,
      scrollPx = scrollPx,
      colors = colors,
      handleWidth = handleWidth,
      touchSize = touchSize,
      onDragTo = { contentX ->
        val moved = sourceTimeAfter(Duration.ZERO, scale.timeAt(contentX), speed)
        onRangeChange(constraint.constrain(TimeRange(range.start, moved), TrimHandle.End, duration))
      },
    )
  }
}

/**
 * The trim window over the strip of the [Timeline] this is drawn in: a scrim on what the trim leaves out, and a handle
 * at each end.
 *
 * Reads the scale, the scroll and the colours from the [TimelineScope], so the handles sit over the tiles they name at
 * every zoom and scroll. Controlled the same way as the unscoped form: a drag reports the range it wants through
 * [onRangeChange] and draws whatever [range] is next passed back in. Placed in a [Timeline]'s overlay, it is drawn
 * under whatever comes after it there.
 *
 * ```
 * Timeline(
 *   // ...
 *   overlay = {
 *     TimelineTrim(range = trimRange, onRangeChange = { trimRange = it })
 *     TimelinePlayhead(position)
 *   },
 * )
 * ```
 *
 * @param range Where the trim currently sits. An open end runs to the end of the source, and stays open while the start
 * handle moves. Dragging the end handle closes it, since that gesture is the caller naming an end.
 * @param onRangeChange Called with the range a gesture asks for, already constrained.
 * @param modifier Modifier for the overlay, which fills whatever it is placed in.
 * @param constraint What the gesture is allowed to produce.
 * @param handleWidth How wide a handle is drawn.
 * @param touchSize How wide a handle answers to a finger, which is wider than it is drawn.
 * @param speed The speed the clip plays at, at one factor or along a ramp. The strip's axis is composition time and
 * [range] is source time, so a handle is drawn at the output length of its source time and a drag writes the source
 * time where it lands.
 */
@Composable
public fun TimelineScope.TimelineTrim(
  range: TimeRange,
  onRangeChange: (TimeRange) -> Unit,
  modifier: Modifier = Modifier,
  constraint: TrimConstraint = TimelineDefaults.TrimConstraint,
  handleWidth: Dp = TimelineDefaults.HandleWidth,
  touchSize: Dp = TimelineDefaults.TouchSize,
  speed: ClipSpeed = ClipSpeed.Normal,
) {
  TimelineTrim(
    range = range,
    scale = timeline.scale,
    onRangeChange = onRangeChange,
    modifier = modifier,
    scrollPx = timeline::scrollPx,
    constraint = constraint,
    colors = colors,
    handleWidth = handleWidth,
    touchSize = touchSize,
    speed = speed,
  )
}

@Composable
private fun TrimHandleBar(
  time: Duration,
  handle: TrimHandle,
  scale: TimelineScale,
  scrollPx: () -> Float,
  colors: TimelineColors,
  handleWidth: Dp,
  touchSize: Dp,
  onDragTo: (Float) -> Unit,
) {
  val halfTouch = with(LocalDensity.current) { touchSize.toPx() / 2f }

  val currentTime by rememberUpdatedState(time)
  val currentScale by rememberUpdatedState(scale)
  val currentOnDragTo by rememberUpdatedState(onDragTo)

  Box(
    modifier =
      Modifier
        .offset { IntOffset((scale.xOf(time) - scrollPx() - halfTouch).roundToInt(), 0) }
        .width(touchSize)
        .fillMaxHeight()
        .pointerInput(handle) {
          var origin = 0f
          var travelled = 0f
          detectHorizontalDragGestures(
            onDragStart = {
              origin = currentScale.xOf(currentTime)
              travelled = 0f
            },
          ) { change, delta ->
            change.consume()
            travelled += delta
            currentOnDragTo(origin + travelled)
          }
        },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier.width(handleWidth).fillMaxHeight().background(colors.trimHandle),
      contentAlignment = Alignment.Center,
    ) {
      Box(Modifier.size(width = GRIP_WIDTH, height = GRIP_HEIGHT).background(colors.trimHandleGrip))
    }
  }
}

private val GRIP_WIDTH = 2.dp
private val GRIP_HEIGHT = 18.dp

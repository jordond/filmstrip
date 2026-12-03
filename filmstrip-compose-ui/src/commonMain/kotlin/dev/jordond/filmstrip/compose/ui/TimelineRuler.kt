package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import kotlin.math.floor
import kotlin.time.Duration

/**
 * Tick marks and time labels above the strip.
 *
 * The tick unit follows the zoom rather than being fixed, so the labels stay a readable distance apart whether the
 * whole source is on screen or a fraction of a second is. Scroll is read while drawing, so a scrolling timeline redraws
 * the ruler without recomposing it.
 *
 * @param scale What the ticks are laid out against.
 * @param modifier Modifier for the ruler.
 * @param scrollPx How far the timeline has scrolled, in content pixels.
 * @param height How tall the ruler is drawn.
 * @param colors What the ruler paints with.
 * @param minTickSpacing How close two ticks may be drawn before a coarser unit is chosen.
 * @param label What each tick says.
 */
@Composable
public fun TimelineRuler(
  scale: TimelineScale,
  modifier: Modifier = Modifier,
  scrollPx: () -> Float = { 0f },
  height: Dp = TimelineDefaults.RulerHeight,
  colors: TimelineColors = TimelineDefaults.colors(),
  minTickSpacing: Dp = TimelineDefaults.MinTickSpacing,
  label: (time: Duration, interval: Duration) -> String = TimelineDefaults::clockLabel,
) {
  val measurer = rememberTextMeasurer(cacheSize = LABEL_CACHE_SIZE)
  val minSpacingPx = with(LocalDensity.current) { minTickSpacing.toPx() }
  val interval = remember(scale, minSpacingPx) { scale.tickInterval(minSpacingPx) }
  val style = remember(colors) { TextStyle(color = colors.rulerLabel, fontSize = LABEL_SIZE) }

  Canvas(modifier.fillMaxWidth().height(height)) {
    val step = scale.widthOf(interval)
    if (step <= 0f) return@Canvas

    val offset = scrollPx()
    val tickHeight = size.height * TICK_FRACTION
    var index = floor(offset / step).toInt().coerceAtLeast(0)

    while (true) {
      val x = index * step - offset
      if (x > size.width) break

      val time = interval * index
      if (time > scale.duration) break

      drawLine(
        color = colors.ruler,
        start = Offset(x, size.height - tickHeight),
        end = Offset(x, size.height),
      )
      drawText(
        textMeasurer = measurer,
        text = label(time, interval),
        topLeft = Offset(x + LABEL_INSET, 0f),
        style = style,
      )

      index++
    }
  }
}

/**
 * Tick marks and time labels above the strip of the [Timeline] this is drawn in.
 *
 * Reads the scale, the scroll and the colours from the [TimelineScope], so it lines up with the strip under it and
 * follows every zoom and scroll without being told. This is the default ruler of a [Timeline].
 *
 * @param modifier Modifier for the ruler.
 * @param height How tall the ruler is drawn.
 * @param minTickSpacing How close two ticks may be drawn before a coarser unit is chosen.
 * @param label What each tick says.
 */
@Composable
public fun TimelineScope.TimelineRuler(
  modifier: Modifier = Modifier,
  height: Dp = TimelineDefaults.RulerHeight,
  minTickSpacing: Dp = TimelineDefaults.MinTickSpacing,
  label: (time: Duration, interval: Duration) -> String = TimelineDefaults::clockLabel,
) {
  TimelineRuler(
    scale = timeline.scale,
    modifier = modifier,
    scrollPx = timeline::scrollPx,
    height = height,
    colors = colors,
    minTickSpacing = minTickSpacing,
    label = label,
  )
}

private val LABEL_SIZE = 10.sp
private const val LABEL_INSET = 3f
private const val TICK_FRACTION = 0.35f

private const val LABEL_CACHE_SIZE = 32

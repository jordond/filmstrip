package dev.jordond.filmstrip.sample.stories

import dev.jordond.filmstrip.compose.overlay.OverlayTransform
import dev.jordond.filmstrip.geometry.Anchor
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class Snap(
  val transform: OverlayTransform,
  val vertical: Boolean = false,
  val horizontal: Boolean = false,
  val level: Boolean = false,
)

internal fun snapped(transform: OverlayTransform): Snap {
  val vertical = abs(transform.center.x - MIDDLE) <= CENTER_SNAP
  val horizontal = abs(transform.center.y - MIDDLE) <= CENTER_SNAP
  val quarter = (transform.rotationDegrees / QUARTER_TURN).roundToInt() * QUARTER_TURN
  val level = transform.rotationDegrees != quarter && abs(transform.rotationDegrees - quarter) <= TURN_SNAP
  if (!vertical && !horizontal && !level) return Snap(transform)
  return Snap(
    transform =
      OverlayTransform(
        center =
          Anchor(
            if (vertical) MIDDLE else transform.center.x,
            if (horizontal) MIDDLE else transform.center.y,
          ),
        scale = transform.scale,
        rotationDegrees = if (level) quarter else transform.rotationDegrees,
      ),
    vertical = vertical,
    horizontal = horizontal,
    level = level,
  )
}

internal const val CENTER_SNAP: Float = 0.015f

internal const val TURN_SNAP: Float = 3f

private const val MIDDLE = 0.5f
private const val QUARTER_TURN = 90f

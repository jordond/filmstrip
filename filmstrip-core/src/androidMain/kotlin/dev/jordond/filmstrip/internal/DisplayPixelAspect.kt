package dev.jordond.filmstrip.internal

import kotlin.math.abs

internal fun pixelAspectOfDisplay(
  width: Int,
  height: Int,
  displayWidth: Int,
  displayHeight: Int,
): Float? {
  if (width <= 0 || height <= 0 || displayWidth <= 0 || displayHeight <= 0) return null
  val ratio = displayWidth.toFloat() * height / (displayHeight.toFloat() * width)
  return ratio.takeIf { abs(it - 1f) > SQUARE_TOLERANCE }
}

private const val SQUARE_TOLERANCE = 0.005f

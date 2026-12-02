package dev.jordond.filmstrip.compose.ui.component

internal actual fun wheelNotches(
  delta: Float,
  density: Float,
): Float = delta * density / CSS_PIXELS_PER_NOTCH

private const val CSS_PIXELS_PER_NOTCH = 100f

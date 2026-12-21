package dev.jordond.filmstrip.sample.ui.screen

import kotlin.math.roundToInt

internal const val EXPORT_CELLS: Int = 16

internal fun litCells(fraction: Float): Int =
  if (fraction.isNaN()) 0 else (fraction * EXPORT_CELLS).roundToInt().coerceIn(0, EXPORT_CELLS)

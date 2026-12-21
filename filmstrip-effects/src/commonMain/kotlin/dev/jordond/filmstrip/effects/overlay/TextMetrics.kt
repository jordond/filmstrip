package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.style.TextStyle
import kotlin.math.roundToInt

internal const val CAP_PROBE_SIZE: Float = 100f

internal fun TextStyle.capHeightOn(frame: Size): Float = fontSize * frame.height

internal fun TextStyle.wrapWidthOn(frame: Size): Int = (maxWidth * frame.width).roundToInt().coerceAtLeast(1)

internal fun TextStyle.platePaddingOn(frame: Size): Int =
  if (backgroundColor == null) 0 else (capHeightOn(frame) * PLATE_PADDING).roundToInt()

internal fun plateSide(
  block: Long,
  padding: Int,
): Long = if (block > Long.MAX_VALUE - 2L * padding) Long.MAX_VALUE else block + 2L * padding

private const val PLATE_PADDING = 0.3f

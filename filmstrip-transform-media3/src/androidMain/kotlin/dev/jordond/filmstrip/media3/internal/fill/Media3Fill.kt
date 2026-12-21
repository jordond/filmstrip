package dev.jordond.filmstrip.media3.internal.fill

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.effects.media3WorkingLight
import dev.jordond.filmstrip.media.HdrTransfer

internal fun fillComponents(
  color: ArgbColor,
  transfer: HdrTransfer?,
): FloatArray {
  if (transfer == null) {
    return floatArrayOf(
      color.red / MAX_CODE,
      color.green / MAX_CODE,
      color.blue / MAX_CODE,
    )
  }

  return media3WorkingLight(authoredHdrNits(color), transfer)
}

private const val MAX_CODE = 255f

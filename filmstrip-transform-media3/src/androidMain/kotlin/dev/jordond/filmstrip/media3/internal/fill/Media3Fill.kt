package dev.jordond.filmstrip.media3.internal.fill

import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.effects.media3WorkingLight
import dev.jordond.filmstrip.media.HdrTransfer

internal fun fillComponents(
  color: Int,
  transfer: HdrTransfer?,
): FloatArray {
  if (transfer == null) {
    return floatArrayOf(
      ((color shr 16) and 0xFF) / 255f,
      ((color shr 8) and 0xFF) / 255f,
      (color and 0xFF) / 255f,
    )
  }

  return media3WorkingLight(authoredHdrNits(color), transfer)
}

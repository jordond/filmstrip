package dev.jordond.filmstrip.effects.overlay

internal fun fitsTextureSide(
  width: Int,
  height: Int,
  maxSide: Int,
): Boolean = width <= maxSide && height <= maxSide

internal fun textPastTextureSide(
  width: Int,
  height: Int,
  maxSide: Int,
  graphicsApi: String,
): String = "The $width by $height text is too long to draw. ${textureHolds(maxSide, graphicsApi)}"

internal fun picturePastTextureSide(
  width: Int,
  height: Int,
  maxSide: Int,
  graphicsApi: String,
): String = "The $width by $height picture is too long to draw. ${textureHolds(maxSide, graphicsApi)}"

private fun textureHolds(
  maxSide: Int,
  graphicsApi: String,
): String = "A $graphicsApi texture on this device holds at most $maxSide pixels on a side."

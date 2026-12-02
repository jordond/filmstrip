package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.texelAffine

internal fun textureMatrixOf(
  orientation: PictureOrientation,
  stored: Size,
): FloatArray {
  val shown = orientation.orientedSize(stored)
  val map = orientation.texelAffine(stored)
  val acrossX = map.acrossX.toFloat()
  val acrossY = map.acrossY.toFloat()
  val downX = map.downX.toFloat()
  val downY = map.downY.toFloat()
  val offsetX = map.offsetX.toFloat()
  val offsetY = map.offsetY.toFloat()
  val width = stored.width.toFloat()
  val height = stored.height.toFloat()
  return floatArrayOf(
    acrossX * shown.width / width,
    acrossY * shown.width / height,
    0f,
    downX * shown.height / width,
    downY * shown.height / height,
    0f,
    offsetX / width,
    offsetY / height,
    1f,
  )
}

internal fun cellWindowOf(
  cell: PictureCrop?,
  shown: Size,
): FloatArray {
  if (cell == null) return floatArrayOf(0f, 0f, 1f, 1f, 0f, 0f)
  val width = shown.width.toFloat()
  val height = shown.height.toFloat()
  return floatArrayOf(
    cell.left / width,
    cell.top / height,
    cell.size.width / width,
    cell.size.height / height,
    HALF_TEXEL / width,
    HALF_TEXEL / height,
  )
}

private const val HALF_TEXEL = 0.5f

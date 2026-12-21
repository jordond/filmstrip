package dev.jordond.filmstrip.picture

import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * A chroma plane stretched to the size of its picture with libwebp's fancy upsampler.
 *
 * Every texel takes the four nearest chroma samples weighted nine, three, three and one sixteenths, with the nearest
 * counting nine. A plane as tall as the picture is stretched across only, each texel taking its two nearest samples
 * three to one. A plane as wide and as tall as the picture comes back as it is. Samples keep whatever bit depth they
 * were stored at.
 *
 * @param plane The chroma samples, [planeWidth] by [planeHeight], row by row.
 * @param planeWidth The plane's width, the picture's [width] or half of it rounded up.
 * @param planeHeight The plane's height, the picture's [height] or half of it rounded up.
 * @param width The picture's width in texels.
 * @param height The picture's height in texels.
 * @return [width] by [height] samples, row by row.
 * @throws IllegalArgumentException when the plane is not a size [width] and [height] allow, or holds the wrong
 * number of samples.
 */
@InternalFilmstripApi
public fun upsampledChroma(
  plane: IntArray,
  planeWidth: Int,
  planeHeight: Int,
  width: Int,
  height: Int,
): IntArray {
  require(width > 0 && height > 0) { "A picture is at least one texel, and $width by $height is not." }
  val halfWidth = (width + 1) / 2
  val halfHeight = (height + 1) / 2
  require(planeWidth == width || planeWidth == halfWidth) {
    "A chroma plane is $width or $halfWidth wide for a picture $width wide, and $planeWidth is not."
  }
  require(planeHeight == height || planeHeight == halfHeight) {
    "A chroma plane is $height or $halfHeight tall for a picture $height tall, and $planeHeight is not."
  }
  val expected = planeWidth * planeHeight
  require(plane.size == expected) { "The plane holds ${plane.size} samples, not $expected." }
  if (planeWidth == width && planeHeight == height) return plane.copyOf()
  require(planeWidth == halfWidth) { "A plane as wide as the picture is not stretched down." }
  val out = IntArray(width * height)
  val top = IntArray(width)
  val bottom = IntArray(width)

  fun store(
    row: Int,
    from: IntArray,
  ) {
    from.copyInto(out, row * width, 0, width)
  }
  if (planeHeight == height) {
    for (row in 0 until height) {
      upsampleChromaPair(planeWidth, width, row, row, top, null) { plane[it] }
      store(row, top)
    }
    return out
  }
  upsampleChromaPair(planeWidth, width, 0, 0, top, null) { plane[it] }
  store(0, top)
  var row = 1
  while (row + 1 < height) {
    upsampleChromaPair(planeWidth, width, (row - 1) / 2, (row + 1) / 2, top, bottom) { plane[it] }
    store(row, top)
    store(row + 1, bottom)
    row += 2
  }
  if (row < height) {
    val last = (height - 1) / 2
    upsampleChromaPair(planeWidth, width, last, last, top, null) { plane[it] }
    store(row, top)
  }
  return out
}

internal inline fun upsampleChromaPair(
  chromaWidth: Int,
  width: Int,
  topRow: Int,
  currentRow: Int,
  top: IntArray,
  bottom: IntArray?,
  sample: (Int) -> Int,
) {
  val topAt = topRow * chromaWidth
  val currentAt = currentRow * chromaWidth
  var topLeft = sample(topAt)
  var left = sample(currentAt)
  top[0] = (3 * topLeft + left + 2) shr 2
  if (bottom != null) bottom[0] = (3 * left + topLeft + 2) shr 2
  val lastPair = (width - 1) shr 1
  for (x in 1..lastPair) {
    val above = sample(topAt + x)
    val here = sample(currentAt + x)
    val sum = topLeft + above + left + here + 8
    val diagonalOne = (sum + 2 * (above + left)) shr 3
    val diagonalTwo = (sum + 2 * (topLeft + here)) shr 3
    top[2 * x - 1] = (diagonalOne + topLeft) shr 1
    top[2 * x] = (diagonalTwo + above) shr 1
    if (bottom != null) {
      bottom[2 * x - 1] = (diagonalTwo + left) shr 1
      bottom[2 * x] = (diagonalOne + here) shr 1
    }
    topLeft = above
    left = here
  }
  if (width and 1 == 0) {
    top[width - 1] = (3 * topLeft + left + 2) shr 2
    if (bottom != null) bottom[width - 1] = (3 * left + topLeft + 2) shr 2
  }
}

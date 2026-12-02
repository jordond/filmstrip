package dev.jordond.filmstrip.picture

import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.MalformedPicture
import dev.jordond.filmstrip.picture.bytes.malformed

internal class JxlHeader(
  val width: Int,
  val height: Int,
  val orientation: PictureOrientation,
)

internal fun jxlHeaderOf(codestream: ByteView): JxlHeader {
  if (!codestream.matches(0, JXL_CODESTREAM)) malformed()
  val bits = JxlBitReader(codestream, JXL_CODESTREAM.size * 8L)
  val small = bits.read(1) == 1
  val height = bits.side(small)
  val ratio = bits.read(3)
  val width = if (ratio == 0) bits.side(small) else (height.toLong() * RATIOS[ratio] / RATIO_BASE[ratio]).toInt()
  val orientation =
    when {
      bits.read(1) == 1 -> PictureOrientation.Normal
      bits.read(1) == 0 -> PictureOrientation.Normal
      else -> PictureOrientation.ofExif(bits.read(3) + 1)
    }
  return JxlHeader(width, height, orientation)
}

private class JxlBitReader(
  private val view: ByteView,
  private var position: Long,
) {
  fun read(count: Int): Int {
    var value = 0
    for (bit in 0 until count) {
      val byte = view.u8((position ushr 3).toInt())
      value = value or (((byte ushr (position and 7).toInt()) and 1) shl bit)
      position++
    }
    return value
  }

  fun side(small: Boolean): Int = if (small) (read(5) + 1) * 8 else read(SIZE_BITS[read(2)]) + 1
}

private val SIZE_BITS = intArrayOf(9, 13, 18, 30)

private val RATIOS = longArrayOf(0, 1, 12, 4, 3, 16, 5, 2)
private val RATIO_BASE = longArrayOf(1, 1, 10, 3, 2, 9, 4, 1)

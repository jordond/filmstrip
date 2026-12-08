package dev.jordond.filmstrip.media.remux

internal class Vp9Config(
  val profile: Int,
  val bitDepth: Int,
  val chromaSubsampling: Int,
  val isFullRange: Boolean,
)

private const val RGB = 7

internal fun vp9ConfigOf(head: ByteArray): Vp9Config? {
  var position = 0

  fun bits(count: Int): Int? {
    var value = 0
    repeat(count) {
      if (position ushr 3 >= head.size) return null
      value = (value shl 1) or ((head[position ushr 3].toInt() ushr (7 - (position and 7))) and 1)
      position++
    }
    return value
  }
  if (bits(2) != 2) return null
  val low = bits(1) ?: return null
  val high = bits(1) ?: return null
  val profile = (high shl 1) or low
  if (profile == 3) bits(1)
  if (bits(1) != 0) return null
  if (bits(1) != 0) return null
  bits(2)
  if (bits(24) != 0x498342) return null
  val bitDepth = if (profile >= 2) (if (bits(1) == 1) 12 else 10) else 8
  val colourSpace = bits(3) ?: return null
  val wide = profile == 1 || profile == 3
  if (colourSpace == RGB) {
    if (!wide) return null
    return Vp9Config(profile, bitDepth, CHROMA_444, true)
  }
  val range = bits(1) ?: return null
  var horizontal = 1
  var vertical = 1
  if (wide) {
    horizontal = bits(1) ?: return null
    vertical = bits(1) ?: return null
  }
  val chroma =
    when {
      horizontal == 1 && vertical == 1 -> CHROMA_420_COLOCATED
      horizontal == 1 -> CHROMA_422
      vertical == 0 -> CHROMA_444
      else -> refuseRemux("Apple's remux keeps 4:2:0, 4:2:2 and 4:4:4 VP9 only")
    }
  return Vp9Config(profile, bitDepth, chroma, range == 1)
}

private const val CHROMA_420_COLOCATED = 1
private const val CHROMA_422 = 2
private const val CHROMA_444 = 3

private val LEVELS =
  listOf(
    36_864 to 10,
    73_728 to 11,
    122_880 to 20,
    245_760 to 21,
    552_960 to 30,
    983_040 to 31,
    2_228_224 to 40,
    8_912_896 to 50,
    35_651_584 to 60,
  )

internal fun vp9LevelOf(
  width: Int,
  height: Int,
): Int {
  val samples = width.toLong() * height
  return LEVELS.firstOrNull { samples <= it.first }?.second ?: 62
}

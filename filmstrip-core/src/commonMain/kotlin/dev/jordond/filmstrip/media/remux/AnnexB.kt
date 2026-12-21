package dev.jordond.filmstrip.media.remux

import dev.jordond.filmstrip.picture.heif.spsLayout
import dev.jordond.filmstrip.picture.heif.unescape
import kotlinx.io.Buffer

internal class NalUnit(
  val start: Int,
  val end: Int,
)

internal fun splitAnnexB(
  data: ByteArray,
  from: Int = 0,
  to: Int = data.size,
): List<NalUnit> {
  val units = ArrayList<NalUnit>()
  forEachAnnexBUnit(data, from, to) { start, end -> units += NalUnit(start, end) }
  return units
}

internal inline fun forEachAnnexBUnit(
  data: ByteArray,
  from: Int = 0,
  to: Int = data.size,
  visit: (start: Int, end: Int) -> Unit,
) {
  var begin = -1
  var i = from
  while (i + 2 < to) {
    if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
      if (begin >= 0) {
        val end = trimmedEnd(data, begin, i)
        if (end > begin) visit(begin, end)
      }
      begin = i + 3
      i += 3
    } else {
      i++
    }
  }
  if (begin >= 0) {
    val end = trimmedEnd(data, begin, to)
    if (end > begin) visit(begin, end)
  }
}

internal fun trimmedEnd(
  data: ByteArray,
  begin: Int,
  end: Int,
): Int {
  var last = end
  while (last > begin && data[last - 1].toInt() == 0) last--
  return last
}

internal class AccessUnit(
  val payload: Buffer,
  val size: Long,
  val isKey: Boolean,
  val parameterSets: List<ByteArray>,
)

internal const val MAX_ACCESS_UNIT_SETS = 1024

internal fun lengthPrefixed(
  data: ByteArray,
  isHevc: Boolean,
  from: Int = 0,
  to: Int = data.size,
): AccessUnit {
  val out = Buffer()
  val sets = ArrayList<ByteArray>()
  var key = false
  for (unit in splitAnnexB(data, from, to)) {
    val first = data[unit.start].toInt()
    val type = if (isHevc) (first shr 1) and 0x3F else first and 0x1F
    val isAud = if (isHevc) type == 35 else type == 9
    if (isAud) continue
    val isSet = if (isHevc) type in 32..34 else type == 7 || type == 8
    if (isSet) {
      if (sets.size == MAX_ACCESS_UNIT_SETS) {
        malformedRemux("more than $MAX_ACCESS_UNIT_SETS parameter sets in one access unit")
      }
      sets += data.copyOfRange(unit.start, unit.end)
    }
    if (if (isHevc) type in 16..23 else type == 5) key = true
    val length = unit.end - unit.start
    out.writeInt(length)
    out.write(data, unit.start, unit.end)
  }
  return AccessUnit(out, out.size, key, sets)
}

internal class PictureSize(
  val width: Int,
  val height: Int,
)

internal fun avcSize(sps: ByteArray): PictureSize? = runCatching { AvcSps(unescape(sps)).size() }.getOrNull()

internal fun hevcSize(sps: ByteArray): PictureSize? =
  spsLayout(unescape(sps))?.size?.let { PictureSize(it.width, it.height) }

internal class AvcFormat(
  val profile: Int,
  val chroma: Int,
  val lumaDepth: Int,
  val chromaDepth: Int,
)

internal fun avcFormat(sps: ByteArray): AvcFormat? =
  runCatching {
    val reader = AvcSps(unescape(sps))
    reader.size()
    reader.format
  }.getOrNull()

internal val HIGH_PROFILES = setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)

private class AvcSps(
  private val bytes: ByteArray,
) {
  private var position = 8L

  var format: AvcFormat = AvcFormat(0, 1, 8, 8)
    private set

  private fun bit(): Int {
    val at = position.toInt()
    if (at ushr 3 >= bytes.size) malformedRemux("SPS ends early")
    position++
    return (bytes[at ushr 3].toInt() ushr (7 - (at and 7))) and 1
  }

  private fun bits(count: Int): Int {
    var value = 0
    repeat(count) { value = (value shl 1) or bit() }
    return value
  }

  private fun ue(): Int {
    var zeros = 0
    while (bit() == 0) if (++zeros > 31) malformedRemux("SPS number too long")
    return ((1L shl zeros) - 1 + bits(zeros).toLong()).toInt()
  }

  private fun se(): Int {
    val code = ue()
    return if (code and 1 == 1) (code + 1) / 2 else -(code / 2)
  }

  private fun scalingList(size: Int) {
    var last = 8
    var next = 8
    repeat(size) {
      if (next != 0) next = (last + se() + 256) % 256
      if (next != 0) last = next
    }
  }

  fun size(): PictureSize {
    val profile = bits(8)
    bits(16)
    ue()
    var chroma = 1
    var lumaDepth = 8
    var chromaDepth = 8
    if (profile in HIGH_PROFILES) {
      chroma = ue()
      if (chroma == 3) bit()
      lumaDepth = ue() + 8
      chromaDepth = ue() + 8
      bit()
      if (bit() ==
        1
      ) {
        repeat(if (chroma != 3) 8 else 12) { index -> if (bit() == 1) scalingList(if (index < 6) 16 else 64) }
      }
    }
    format = AvcFormat(profile, chroma, lumaDepth, chromaDepth)
    ue()
    when (ue()) {
      0 -> {
        ue()
      }
      1 -> {
        bit()
        se()
        se()
        repeat(ue()) { se() }
      }
    }
    ue()
    bit()
    val widthUnits = ue() + 1
    val heightUnits = ue() + 1
    val frameOnly = bit()
    if (frameOnly == 0) bit()
    bit()
    var left = 0
    var right = 0
    var top = 0
    var bottom = 0
    if (bit() == 1) {
      left = ue()
      right = ue()
      top = ue()
      bottom = ue()
    }
    val unitX = if (chroma == 0 || chroma == 3) 1 else 2
    val unitY = (if (chroma == 1) 2 else 1) * (2 - frameOnly)
    val width = widthUnits.toLong() * 16 - (left.toLong() + right) * unitX
    val height = (2 - frameOnly) * heightUnits.toLong() * 16 - (top.toLong() + bottom) * unitY
    val widest = Int.MAX_VALUE.toLong()
    return PictureSize(width.coerceIn(0L, widest).toInt(), height.coerceIn(0L, widest).toInt())
  }
}

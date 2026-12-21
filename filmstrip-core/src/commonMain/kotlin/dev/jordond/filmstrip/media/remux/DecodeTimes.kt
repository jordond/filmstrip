package dev.jordond.filmstrip.media.remux

internal class DecodeTimes(
  val decode: LongArray,
  val offsets: LongArray,
  val shift: Long,
)

internal fun decodeTimesOf(pts: LongArray): DecodeTimes {
  if (pts.isEmpty()) return DecodeTimes(LongArray(0), LongArray(0), 0)
  val sorted = pts.sortedArray()
  var shift = 0L
  for (i in pts.indices) shift = maxOf(shift, sorted[i] - pts[i])
  val first = sorted[0]
  return DecodeTimes(
    LongArray(pts.size) { sorted[it] - first },
    LongArray(pts.size) { pts[it] - sorted[it] + shift },
    shift,
  )
}

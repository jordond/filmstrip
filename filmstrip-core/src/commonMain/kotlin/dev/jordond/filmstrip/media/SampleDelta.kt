package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.picture.PictureWalk
import dev.jordond.filmstrip.picture.bytes.MalformedPicture
import dev.jordond.filmstrip.picture.bytes.malformed

// The sample duration of the `stts` run holding the most samples under the `minf` between start and end. A table that
// does not parse gives null rather than losing the track's other fields.
internal suspend fun PictureWalk.commonSampleDelta(
  start: Long,
  end: Long,
): Long? =
  try {
    var delta: Long? = null
    forEachChild(start, end) { type, tableStart, tableEnd ->
      if (type == STBL) {
        forEachChild(tableStart, tableEnd) { boxType, boxStart, boxEnd ->
          if (boxType == STTS) delta = longestRunDelta(boxStart, boxEnd)
        }
      }
    }
    delta
  } catch (_: MalformedPicture) {
    null
  }

private suspend fun PictureWalk.longestRunDelta(
  start: Long,
  end: Long,
): Long? {
  val count = u32(start + 4, limit = end)
  if (count > (end - start - 8) / 8) malformed()
  var most = 0L
  var delta: Long? = null
  var entry = start + 8
  repeat(count.toInt()) {
    val samples = u32(entry, limit = end)
    val run = u32(entry + 4, limit = end)
    if (run > 0 && samples > most) {
      most = samples
      delta = run
    }
    entry += 8
  }
  return delta
}

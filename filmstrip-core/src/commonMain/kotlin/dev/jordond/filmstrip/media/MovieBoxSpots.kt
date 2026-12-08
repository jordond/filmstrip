package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.picture.PictureWalk
import dev.jordond.filmstrip.picture.RangedPicture
import dev.jordond.filmstrip.picture.bytes.MalformedPicture
import dev.jordond.filmstrip.picture.bytes.fourcc
import dev.jordond.filmstrip.picture.topLevelBox
import dev.jordond.filmstrip.picture.walkPicture

/**
 * Where the fields a writer may patch in place sit in an MP4 or QuickTime file, as byte offsets from the file start.
 *
 * Every spot is a fixed-size field, so overwriting it moves no box. [majorBrand] and [minorVersion] are four bytes
 * each, and [compatibleBrandCount] four-byte brands follow from [compatibleBrands]. [trackSize] holds the video
 * track's `tkhd` width then height, each four bytes of 16.16 fixed point. [pixelAspect] holds the horizontal then the
 * vertical spacing of the video entry's `pasp` box, four bytes each.
 *
 * @property trackSize Null when the movie has no video track or its `tkhd` has an unexpected size.
 * @property pixelAspect Null when the movie has no video track or its entry has no whole `pasp` box.
 */
@InternalFilmstripApi
public class MovieBoxSpots(
  public val majorBrand: Long,
  public val minorVersion: Long,
  public val compatibleBrands: Long,
  public val compatibleBrandCount: Int,
  public val trackSize: Long?,
  public val pixelAspect: Long?,
)

/**
 * The [MovieBoxSpots] of a file of [size] bytes, or null when it has no `ftyp` and `moov` box or does not parse.
 *
 * The first video track is the one the track and pixel aspect spots describe.
 *
 * @param read Reads up to `count` bytes of the file starting at `start`, handing back fewer when the file ends first.
 */
@InternalFilmstripApi
public suspend fun movieBoxSpotsOf(
  size: Long,
  read: suspend (start: Long, count: Int) -> ByteArray,
): MovieBoxSpots? = walkPicture(RangedPicture(size, read)) { boxSpots() }

private suspend fun PictureWalk.boxSpots(): MovieBoxSpots? {
  var brands: Pair<Long, Long>? = null
  var video: VideoSpots? = null
  var pos = 0L
  while (pos < size) {
    val (end, header) = topLevelBox(pos)
    when (u32(pos + 4).toInt()) {
      FTYP -> brands = (pos + header) to end
      MOOV -> video = videoSpots(pos + header, end)
    }
    pos = end
  }
  val (start, end) = brands ?: return null
  val found = video ?: return null
  if (end - start < FTYP_FIXED) return null
  return MovieBoxSpots(
    majorBrand = start,
    minorVersion = start + BRAND_BYTES,
    compatibleBrands = start + FTYP_FIXED,
    compatibleBrandCount = ((end - start - FTYP_FIXED) / BRAND_BYTES).toInt(),
    trackSize = found.trackSize,
    pixelAspect = found.pixelAspect,
  )
}

private class VideoSpots(
  val trackSize: Long?,
  val pixelAspect: Long?,
)

private suspend fun PictureWalk.videoSpots(
  start: Long,
  end: Long,
): VideoSpots? {
  var found: VideoSpots? = null
  forEachChild(start, end) { type, childStart, childEnd ->
    if (type == TRAK && found == null && handlerOf(childStart, childEnd) == VIDE) {
      found = VideoSpots(trackSizeSpot(childStart, childEnd), pixelAspectSpot(childStart, childEnd))
    }
  }
  return found ?: VideoSpots(null, null)
}

private suspend fun PictureWalk.handlerOf(
  start: Long,
  end: Long,
): Int? {
  var handler: Int? = null
  forEachChild(start, end) { type, childStart, childEnd ->
    if (type == MDIA) {
      forEachChild(childStart, childEnd) { mediaType, mediaStart, mediaEnd ->
        if (mediaType == HDLR) handler = u32(mediaStart + 8, limit = mediaEnd).toInt()
      }
    }
  }
  return handler
}

private suspend fun PictureWalk.trackSizeSpot(
  start: Long,
  end: Long,
): Long? {
  var spot: Long? = null
  forEachChild(start, end) { type, childStart, childEnd ->
    if (type == TKHD) {
      val expected = if (u8(childStart, limit = childEnd) == 1) TKHD_LONG_BYTES else TKHD_SHORT_BYTES
      if (childEnd - childStart == expected) spot = childEnd - TKHD_SIZE_BYTES
    }
  }
  return spot
}

private suspend fun PictureWalk.pixelAspectSpot(
  start: Long,
  end: Long,
): Long? {
  var spot: Long? = null
  try {
    forEachChild(start, end) { type, childStart, childEnd ->
      if (type == MDIA) {
        forEachChild(childStart, childEnd) { mediaType, mediaStart, mediaEnd ->
          if (mediaType == MINF) {
            forEachVideoEntryChild(mediaStart, mediaEnd) { entryType, entryStart, entryEnd ->
              if (entryType == PASP && entryEnd - entryStart == PASP_BYTES) spot = entryStart
            }
          }
        }
      }
    }
  } catch (_: MalformedPicture) {
    spot = null
  }
  return spot
}

private val FTYP = fourcc("ftyp")
private const val BRAND_BYTES = 4L
private const val FTYP_FIXED = 8L
private const val TKHD_SHORT_BYTES = 84L
private const val TKHD_LONG_BYTES = 96L
private const val TKHD_SIZE_BYTES = 8L
private const val PASP_BYTES = 8L

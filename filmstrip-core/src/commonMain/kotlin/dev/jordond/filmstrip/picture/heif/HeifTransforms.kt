package dev.jordond.filmstrip.picture.heif

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.MalformedPicture
import dev.jordond.filmstrip.picture.bytes.fourcc
import dev.jordond.filmstrip.picture.bytes.malformed

internal class HeifTransforms(
  val orientation: PictureOrientation,
  val scalesTurned: Boolean,
  val crop: PictureCrop?,
  val clamped: Boolean,
) {
  val size: Size? get() = crop?.takeUnless { clamped }?.size
}

internal fun ByteView.heifTransformsOf(
  properties: Sequence<Box>,
  frame: Size? = null,
): HeifTransforms {
  var turns = 0
  var axis: Int? = null
  var scalesTurned = false
  var crop = frame?.let { PictureCrop(0, 0, it) }
  var clamped = false
  for (property in properties) {
    when (property.type) {
      IROT -> {
        val turn = within(property.end).u8(property.start) and 3
        if (turn and 1 == 1) axis = axis?.xor(1)
        turns = (turns + turn) and 3
      }
      IMIR -> {
        val mirror = within(property.end).u8(property.start) and 1
        if (axis != null && axis != mirror) turns = (turns + 2) and 3
        axis = if (axis == null) mirror else null
      }
      ISCL -> {
        scalesTurned = scalesTurned || turns != 0 || axis != null
      }
      CLAP -> {
        val uncropped = crop ?: continue
        val orientation = heifOrientationOf(turns, axis)
        val shown = orientation.orientedSize(uncropped.size)
        val kept = clapCrop(property, shown)
        clamped = clamped || kept?.clamped == true
        crop = kept?.let { uncropped.narrowedTo(it, orientation, shown) }
      }
    }
  }
  return HeifTransforms(heifOrientationOf(turns, axis), scalesTurned, crop, clamped)
}

internal fun ByteView.heifListing(
  ipmas: List<Box>,
  item: Long,
  properties: List<Box>,
): List<Box>? = heifListings(ipmas, setOf(item), properties)[item]

internal fun ByteView.heifListings(
  ipmas: List<Box>,
  items: Set<Long>,
  properties: List<Box>,
): Map<Long, List<Box>?> {
  val found = mutableMapOf<Long, List<Box>?>()
  for (ipma in ipmas) {
    if (found.size == items.size) break
    val box = within(ipma.end)
    box.forEachEntry(ipma) { entry, first, count ->
      if (entry in items && entry !in found) {
        val indices = List(count) { box.associationIndex(ipma, first, it) }.filter { it != 0 }
        val listed = indices.map { index -> properties.getOrElse(index - 1) { malformed() } }
        found[entry] = listed.takeIf { it.none { property -> unsupportedIspe(property) } }
      }
      found.size < items.size
    }
  }
  return found
}

private fun ByteView.unsupportedIspe(property: Box): Boolean =
  property.type == ISPE && within(property.end).u8(property.start) != 0

internal fun ByteView.heifExtentOf(listing: List<Box>): Size? =
  heifFrameOf(listing)?.let { heifTransformsOf(listing.asSequence(), it).size }

internal fun ByteView.heifCropOf(listing: List<Box>): PictureCrop? =
  heifFrameOf(listing)?.let { heifTransformsOf(listing.asSequence(), it).crop }

internal fun ByteView.heifFrameOf(listing: List<Box>): Size? {
  var frame: Size? = null
  for (ispe in listing) {
    if (ispe.type != ISPE) continue
    val box = within(ispe.end)
    val width = box.u32(ispe.start + 4)
    val height = box.u32(ispe.start + 8)
    if (width == 0L || height == 0L) return null
    frame = if (width <= Int.MAX_VALUE && height <= Int.MAX_VALUE) Size(width.toInt(), height.toInt()) else null
  }
  return frame
}

internal fun heifOrientationOf(
  turns: Int,
  axis: Int?,
): PictureOrientation {
  val turned = TURNS[turns and 3]
  return when (axis) {
    null -> turned
    TOP_BOTTOM_AXIS -> MIRRORED_TOP_BOTTOM.getValue(turned)
    else -> MIRRORED_LEFT_RIGHT.getValue(turned)
  }
}

private val ISPE = fourcc("ispe")
internal val IROT = fourcc("irot")
internal val IMIR = fourcc("imir")
internal val CLAP = fourcc("clap")
internal val ISCL = fourcc("iscl")

private val TURNS =
  arrayOf(
    PictureOrientation.Normal,
    PictureOrientation.Rotate270,
    PictureOrientation.Rotate180,
    PictureOrientation.Rotate90,
  )

private val MIRRORED_LEFT_RIGHT =
  mapOf(
    PictureOrientation.Normal to PictureOrientation.FlipHorizontal,
    PictureOrientation.Rotate270 to PictureOrientation.Transverse,
    PictureOrientation.Rotate180 to PictureOrientation.FlipVertical,
    PictureOrientation.Rotate90 to PictureOrientation.Transpose,
  )
private val MIRRORED_TOP_BOTTOM =
  mapOf(
    PictureOrientation.Normal to PictureOrientation.FlipVertical,
    PictureOrientation.Rotate270 to PictureOrientation.Transpose,
    PictureOrientation.Rotate180 to PictureOrientation.FlipHorizontal,
    PictureOrientation.Rotate90 to PictureOrientation.Transverse,
  )

private const val TOP_BOTTOM_AXIS = 0

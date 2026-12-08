package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.picture.ByteArrayPicture
import dev.jordond.filmstrip.picture.ByteRangeRead
import dev.jordond.filmstrip.picture.MAX_WALK_READS
import dev.jordond.filmstrip.picture.PictureBytes
import dev.jordond.filmstrip.picture.PictureWalk
import dev.jordond.filmstrip.picture.RangedPicture
import dev.jordond.filmstrip.picture.bytes.malformed
import dev.jordond.filmstrip.picture.completeInPlace
import dev.jordond.filmstrip.picture.walkPicture

/**
 * The codec of the first video track of a WebM or Matroska file when that track is VP8 or VP9 and its `AlphaMode`
 * element is 1, or null for anything else.
 *
 * Such a track carries its alpha plane as a second VP8 or VP9 stream beside each frame, in the block additions with
 * the identifier 1. The file is read from its EBML header, through the segment, up to the `Tracks` element, and the
 * read stops at the first cluster. A segment of unknown size runs to the end of [bytes]. A malformed file, a child
 * element that runs past its parent and one that needs more reads than the budget allows all give null.
 */
@InternalFilmstripApi
public fun webmAlphaModeOf(bytes: ByteArray): CodecKind? = completeInPlace { webmAlphaModeOf(ByteArrayPicture(bytes)) }

internal suspend fun webmAlphaModeOf(
  size: Long,
  read: ByteRangeRead,
): CodecKind? = webmAlphaModeOf(RangedPicture(size, read))

private suspend fun webmAlphaModeOf(picture: PictureBytes): CodecKind? = walkPicture(picture) { alphaTrack() }

/**
 * Whether [payload], the alpha stream's block for one frame, starts a stream that decodes without an earlier frame.
 *
 * For VP8 that is a frame whose first bit is clear. For VP9 it is a frame whose uncompressed header shows a new frame
 * of type key frame. Any other [codec] and an empty [payload] give false.
 */
@InternalFilmstripApi
public fun alphaPayloadIsKeyFrame(
  codec: CodecKind,
  payload: ByteArray,
): Boolean {
  if (payload.isEmpty()) return false
  val first = payload[0].toInt() and BYTE
  return when (codec) {
    CodecKind.Vp8 -> {
      first and VP8_NOT_KEY_BIT == 0
    }
    CodecKind.Vp9 -> {
      if (first ushr VP9_MARKER_SHIFT != VP9_FRAME_MARKER) return false
      val profile = ((first ushr VP9_HIGH_PROFILE_SHIFT) and 1 shl 1) or ((first ushr VP9_LOW_PROFILE_SHIFT) and 1)
      val rest = if (profile == VP9_RESERVED_PROFILE) first shl 1 else first
      val showExisting = (rest ushr VP9_SHOW_EXISTING_SHIFT) and 1
      val frameType = (rest ushr VP9_FRAME_TYPE_SHIFT) and 1
      showExisting == 0 && frameType == 0
    }
    else -> {
      false
    }
  }
}

private class Element(
  val id: Int,
  val start: Long,
  val end: Long,
  val unknownSize: Boolean,
)

private class Elements(
  val walk: PictureWalk,
) {
  var read = 0

  suspend fun next(
    at: Long,
    limit: Long,
  ): Element {
    if (++read > MAX_WALK_READS) malformed()
    val idLength = walk.u8(at, limit).lengthOf(MAX_ID_BYTES)
    var id = 0
    for (index in 0 until idLength) id = (id shl BYTE_BITS) or walk.u8(at + index, limit)
    val sizeAt = at + idLength
    val sizeLength = walk.u8(sizeAt, limit).lengthOf(MAX_SIZE_BYTES)
    val mask = (1 shl (BYTE_BITS - sizeLength)) - 1
    var value = (walk.u8(sizeAt, limit) and mask).toLong()
    var allOnes = (value == mask.toLong())
    for (index in 1 until sizeLength) {
      val byte = walk.u8(sizeAt + index, limit)
      value = (value shl BYTE_BITS) or byte.toLong()
      if (byte != BYTE) allOnes = false
    }
    val start = sizeAt + sizeLength
    if (allOnes) return Element(id, start, limit, unknownSize = true)
    if (value > limit - start) malformed()
    return Element(id, start, start + value, unknownSize = false)
  }

  suspend fun uint(element: Element): Long {
    if (element.end - element.start !in 0..MAX_UINT_BYTES) malformed()
    var value = 0L
    for (at in element.start until element.end) value = (value shl BYTE_BITS) or walk.u8(at, element.end).toLong()
    return value
  }

  suspend fun text(element: Element): String {
    val length = element.end - element.start
    if (length !in 0..MAX_TEXT_BYTES) malformed()
    return walk
      .block(element.start, length)
      .bytes
      .copyOf(length.toInt())
      .decodeToString()
  }

  suspend fun children(
    parent: Element,
    visit: suspend (Element) -> Boolean,
  ) {
    var at = parent.start
    while (at < parent.end) {
      val child = next(at, parent.end)
      if (child.unknownSize && !parent.unknownSize) malformed()
      if (!visit(child)) return
      if (child.unknownSize) return
      at = child.end
    }
  }
}

private fun Int.lengthOf(max: Int): Int {
  val length = if (this == 0) BYTE_BITS + 1 else this.countLeadingZeroBits() - (Int.SIZE_BITS - BYTE_BITS) + 1
  if (length > max) malformed()
  return length
}

private suspend fun PictureWalk.alphaTrack(): CodecKind? {
  val elements = Elements(this)
  val header = elements.next(0, size)
  if (header.id != EBML || header.unknownSize) return null
  var docType: String? = null
  elements.children(header) { child ->
    if (child.id == DOC_TYPE) docType = elements.text(child)
    docType == null
  }
  if (docType != "webm" && docType != "matroska") return null
  val segment = elements.next(header.end, size)
  if (segment.id != SEGMENT) return null
  var found: CodecKind? = null
  var searching = true
  elements.children(segment) { child ->
    when (child.id) {
      TRACKS -> {
        found = elements.firstVideoAlpha(child)
        searching = false
      }
      CLUSTER -> {
        searching = false
      }
    }
    searching
  }
  return found
}

private suspend fun Elements.firstVideoAlpha(tracks: Element): CodecKind? {
  var found: CodecKind? = null
  children(tracks) { entry ->
    if (entry.id != TRACK_ENTRY) return@children true
    var type = 0L
    var codec: CodecKind? = null
    var alpha = false
    children(entry) { field ->
      when (field.id) {
        TRACK_TYPE -> {
          type = uint(field)
        }
        CODEC_ID -> {
          codec =
            when (text(field)) {
              "V_VP8" -> CodecKind.Vp8
              "V_VP9" -> CodecKind.Vp9
              else -> null
            }
        }
        VIDEO -> {
          children(field) { video ->
            if (video.id == ALPHA_MODE) alpha = uint(video) == 1L
            true
          }
        }
      }
      true
    }
    if (type != VIDEO_TRACK) return@children true
    found = codec.takeIf { alpha }
    false
  }
  return found
}

private const val BYTE = 0xFF
private const val BYTE_BITS = 8
private const val MAX_ID_BYTES = 4
private const val MAX_SIZE_BYTES = 8
private const val MAX_UINT_BYTES = 8L
private const val MAX_TEXT_BYTES = 64L

private const val EBML = 0x1A45DFA3
private const val DOC_TYPE = 0x4282
private const val SEGMENT = 0x18538067
private const val TRACKS = 0x1654AE6B
private const val CLUSTER = 0x1F43B675
private const val TRACK_ENTRY = 0xAE
private const val TRACK_TYPE = 0x83
private const val CODEC_ID = 0x86
private const val VIDEO = 0xE0
private const val ALPHA_MODE = 0x53C0
private const val VIDEO_TRACK = 1L

private const val VP8_NOT_KEY_BIT = 1
private const val VP9_FRAME_MARKER = 2
private const val VP9_MARKER_SHIFT = 6
private const val VP9_LOW_PROFILE_SHIFT = 5
private const val VP9_HIGH_PROFILE_SHIFT = 4
private const val VP9_RESERVED_PROFILE = 3
private const val VP9_SHOW_EXISTING_SHIFT = 3
private const val VP9_FRAME_TYPE_SHIFT = 2

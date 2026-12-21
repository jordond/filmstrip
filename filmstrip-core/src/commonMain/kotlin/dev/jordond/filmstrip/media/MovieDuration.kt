package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.color.CodestreamSignal
import dev.jordond.filmstrip.internal.frameRateOf
import dev.jordond.filmstrip.picture.ByteRangeRead
import dev.jordond.filmstrip.picture.PictureWalk
import dev.jordond.filmstrip.picture.RangedPicture
import dev.jordond.filmstrip.picture.bytes.MalformedPicture
import dev.jordond.filmstrip.picture.bytes.fourcc
import dev.jordond.filmstrip.picture.bytes.malformed
import dev.jordond.filmstrip.picture.heif.hvccSpsLayout
import dev.jordond.filmstrip.picture.topLevelBox
import dev.jordond.filmstrip.picture.walkPicture
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

internal suspend fun movieDurationOf(
  size: Long,
  read: ByteRangeRead,
): Duration? = walkPicture(RangedPicture(size, read)) { movieDuration() }

/**
 * How long an MP4 or QuickTime file of [size] bytes plays for, as [movieDurationOf] reads it, for a backend outside
 * core that probes the file itself.
 *
 * @param read Reads up to `count` bytes of the file starting at `start`, handing back fewer when the file ends first.
 */
@InternalFilmstripApi
public suspend fun movieLengthOf(
  size: Long,
  read: suspend (start: Long, count: Int) -> ByteArray,
): Duration? = movieDurationOf(size, read)

internal val MAX_MOVIE_LENGTH: Duration = 7.days

internal class TrackHeader(
  val id: Long,
  val isEnabled: Boolean,
  val handler: Int?,
  val language: String?,
  val signal: CodestreamSignal? = null,
  val frameRate: FrameRate? = null,
  val pixelAspect: PixelAspect? = null,
) {
  val isSound: Boolean get() = handler == SOUN

  val isVideo: Boolean get() = handler == VIDE
}

internal suspend fun trackHeadersOf(
  size: Long,
  read: ByteRangeRead,
): List<TrackHeader>? = walkPicture(RangedPicture(size, read)) { inMovie { start, end -> trackHeaders(start, end) } }

/**
 * The [AudioTrackId] of each of the first [count] audio tracks of a file of [size] bytes that [read] fetches ranges of.
 *
 * An MP4 or QuickTime file names the audio track at each place by the track id in the sound track header at that place,
 * in the order its `moov` box lists them. Any other container, a file [trackHeadersOf] cannot read, and a track past
 * the last sound header are named by their place counted from one. Every id goes through [audioTrackIdOf], and the list
 * is always [count] long.
 *
 * A caller whose reader lists fewer audio tracks than the file has sound headers is paired with the headers by place.
 *
 * @param read Reads up to `count` bytes of the file starting at `start`, handing back fewer when the file ends first.
 */
@InternalFilmstripApi
public suspend fun movieAudioTrackIdsOf(
  size: Long,
  read: suspend (start: Long, count: Int) -> ByteArray,
  count: Int,
): List<AudioTrackId> {
  val headers = trackHeadersOf(size, read)
  val sound = headers.orEmpty().filter { it.isSound }
  return List(count) { ordinal -> audioTrackIdOf(isMovie = headers != null, sound.getOrNull(ordinal)?.id, ordinal) }
}

internal const val MAX_TRACK_HEADERS: Int = 1024

private suspend fun PictureWalk.movieDuration(): Duration? =
  inMovie {
    start,
    end,
    ->
    if (holdsChild(start, end, MVEX)) fragmentedDuration(start, end) else movieHeaderDuration(start, end)
  }

private suspend fun PictureWalk.holdsChild(
  start: Long,
  end: Long,
  wanted: Int,
): Boolean {
  forEachChild(start, end) { type, _, _ -> if (type == wanted) return true }
  return false
}

internal suspend inline fun <T> PictureWalk.inMovie(read: (start: Long, end: Long) -> T?): T? {
  var pos = 0L
  while (pos < size) {
    val (end, header) = topLevelBox(pos)
    if (u32(pos + 4).toInt() == MOOV) return read(pos + header, end)
    pos = end
  }
  return null
}

private suspend fun PictureWalk.trackHeaders(
  start: Long,
  end: Long,
): List<TrackHeader>? {
  val tracks = mutableListOf<TrackHeader>()
  forEachChild(start, end) { type, childStart, childEnd ->
    if (type == TRAK) {
      if (tracks.size == MAX_TRACK_HEADERS) return null
      tracks += trackHeader(childStart, childEnd) ?: return null
    }
  }
  return tracks
}

private suspend fun PictureWalk.trackHeader(
  start: Long,
  end: Long,
): TrackHeader? {
  var id: Long? = null
  var enabled = false
  var handler: Int? = null
  var language: String? = null
  var signal: CodestreamSignal? = null
  var pixelAspect: PixelAspect? = null
  var timescale = 0L
  var delta: Long? = null
  forEachChild(start, end) { type, childStart, childEnd ->
    when (type) {
      TKHD -> {
        val long = u8(childStart, limit = childEnd) == 1
        enabled = u32(childStart, limit = childEnd) and TRACK_ENABLED != 0L
        id = u32(childStart + if (long) 20 else 12, limit = childEnd)
      }
      MDIA -> {
        forEachChild(childStart, childEnd) { mediaType, mediaStart, mediaEnd ->
          when (mediaType) {
            HDLR -> {
              handler = u32(mediaStart + 8, limit = mediaEnd).toInt()
            }
            MDHD -> {
              language = mediaLanguage(mediaStart, mediaEnd)
              timescale = mediaTimescale(mediaStart, mediaEnd)
            }
            MINF -> {
              signal = sampleSignal(mediaStart, mediaEnd)
              pixelAspect = samplePixelAspect(mediaStart, mediaEnd)
              delta = commonSampleDelta(mediaStart, mediaEnd)
            }
          }
        }
      }
    }
  }
  val rate = delta?.takeIf { handler == VIDE && timescale > 0 }?.let { frameRateOf(timescale.toDouble() / it) }
  return id?.let { TrackHeader(it, enabled, handler, language, signal, rate, pixelAspect.takeIf { handler == VIDE }) }
}

private suspend fun PictureWalk.mediaTimescale(
  start: Long,
  end: Long,
): Long = u32(start + if (u8(start, limit = end) == 1) 20 else 12, limit = end)

private suspend fun PictureWalk.sampleSignal(
  start: Long,
  end: Long,
): CodestreamSignal? =
  try {
    var described: CodestreamSignal? = null
    var configured: CodestreamSignal? = null
    forEachVideoEntryChild(start, end) { childType, childStart, childEnd ->
      when (childType) {
        COLR -> described = colorBox(childStart, childEnd) ?: described
        HVCC -> configured = hvccSpsLayout(block(childStart, childEnd - childStart), 0)?.signal
      }
    }
    described ?: configured
  } catch (_: MalformedPicture) {
    null
  }

private suspend fun PictureWalk.samplePixelAspect(
  start: Long,
  end: Long,
): PixelAspect? =
  try {
    var found: PixelAspect? = null
    forEachVideoEntryChild(start, end) { childType, childStart, childEnd ->
      if (childType == PASP) {
        found = pixelAspectOf(u32(childStart, limit = childEnd), u32(childStart + 4, limit = childEnd))
      }
    }
    found
  } catch (_: MalformedPicture) {
    null
  }

internal suspend inline fun PictureWalk.forEachVideoEntryChild(
  start: Long,
  end: Long,
  visit: (type: Int, start: Long, end: Long) -> Unit,
) {
  forEachChild(start, end) { type, tableStart, tableEnd ->
    if (type == STBL) {
      forEachChild(tableStart, tableEnd) { boxType, boxStart, boxEnd ->
        if (boxType == STSD) {
          val entry = boxStart + STSD_HEADER
          val declared = u32(entry, limit = boxEnd)
          val visual = declared >= BOX_HEADER + VISUAL_ENTRY_FIELDS && declared <= boxEnd - entry
          if (visual && u32(entry + 4, limit = boxEnd).toInt() in VISUAL_ENTRIES) {
            forEachChild(entry + BOX_HEADER + VISUAL_ENTRY_FIELDS, entry + declared, visit)
          }
        }
      }
    }
  }
}

private suspend fun PictureWalk.colorBox(
  start: Long,
  end: Long,
): CodestreamSignal? {
  val kind = u32(start, limit = end).toInt()
  if (kind != NCLX && kind != NCLC) return null
  return CodestreamSignal(
    primaries = u16(start + 4, limit = end),
    transfer = u16(start + 6, limit = end),
    matrix = u16(start + 8, limit = end),
    fullRange = if (kind == NCLX) u8(start + 10, limit = end) and FULL_RANGE != 0 else null,
  )
}

private suspend fun PictureWalk.mediaLanguage(
  start: Long,
  end: Long,
): String? {
  val long = u8(start, limit = end) == 1
  val packed = u16(start + if (long) 32 else 20, limit = end)
  if (packed < FIRST_PACKED_LANGUAGE) return null
  return CharArray(3) { letter -> ((packed shr (10 - letter * 5) and 0x1F) + 0x60).toChar() }.concatToString()
}

private suspend fun PictureWalk.movieHeaderDuration(
  start: Long,
  end: Long,
): Duration? {
  var movie: MovieHeader? = null
  val tracks = mutableListOf<Pair<Long, Long>>()
  forEachChild(start, end) { type, childStart, childEnd ->
    when (type) {
      MVHD -> movie = movieHeader(childStart, childEnd)
      TRAK -> tracks += childStart to childEnd
    }
  }
  val header = movie ?: return null
  var longestTrack: Long? = null
  var longestMedia: Duration? = null
  for ((trackStart, trackEnd) in tracks) {
    val span = trackSpan(trackStart, trackEnd, header.timescale)
    span.ticks?.let { longestTrack = maxOf(longestTrack ?: it, it) }
    span.media?.let { longestMedia = maxOf(longestMedia ?: it, it) }
  }
  val track = longestTrack ?: return null
  if (header.ticks - 1 > track) return null
  val length = lengthOf(header.ticks, header.timescale)
  return minOf(length, longestMedia ?: length).takeIf { it <= MAX_MOVIE_LENGTH }
}

private class TrackSpan(
  val ticks: Long?,
  val media: Duration?,
)

private suspend fun PictureWalk.trackSpan(
  start: Long,
  end: Long,
  movieScale: Long,
): TrackSpan {
  var ticks: Long? = null
  var media: Duration? = null
  var delay = 0L
  forEachChild(start, end) { type, childStart, childEnd ->
    when (type) {
      TKHD -> {
        val long = u8(childStart, limit = childEnd) == 1
        ticks = if (long) u64(childStart + 28, limit = childEnd) else knownShort(u32(childStart + 20, limit = childEnd))
      }
      EDTS -> {
        forEachChild(childStart, childEnd) { editType, listStart, listEnd ->
          if (editType == ELST) delay = editOpening(listStart, listEnd, movieScale).second
        }
      }
      MDIA -> {
        media = sampleReach(childStart, childEnd)
      }
    }
  }
  return TrackSpan(ticks?.takeIf { it > 0 }, media?.let { it + lengthOf(delay, movieScale) })
}

private suspend fun PictureWalk.sampleReach(
  start: Long,
  end: Long,
): Duration? {
  var timescale = 0L
  var ticks: Long? = null
  forEachChild(start, end) { type, childStart, childEnd ->
    when (type) {
      MDHD -> {
        timescale = mediaTimescale(childStart, childEnd)
      }
      MINF -> {
        forEachChild(childStart, childEnd) { infoType, infoStart, infoEnd ->
          if (infoType == STBL) {
            forEachChild(infoStart, infoEnd) { tableType, tableStart, tableEnd ->
              if (tableType == STTS) ticks = sampleTicks(tableStart, tableEnd)
            }
          }
        }
      }
    }
  }
  if (timescale <= 0) return null
  return ticks?.takeIf { it > 0 }?.let { lengthOf(it, timescale) }
}

private suspend fun PictureWalk.sampleTicks(
  start: Long,
  end: Long,
): Long {
  val count = u32(start + 4, limit = end)
  if (count > (end - start - 8) / 8) malformed()
  var ticks = 0L
  var entry = start + 8
  repeat(count.toInt()) {
    val samples = u32(entry, limit = end)
    val delta = u32(entry + 4, limit = end)
    if (delta > 0 && samples > (MAX_SAMPLE_TICKS - ticks) / delta) malformed()
    ticks += samples * delta
    entry += 8
  }
  return ticks
}

internal suspend inline fun PictureWalk.forEachChild(
  start: Long,
  end: Long,
  visit: (type: Int, start: Long, end: Long) -> Unit,
) {
  var pos = start
  while (pos < end) {
    val declared = u32(pos, limit = end)
    if (declared < BOX_HEADER || declared > end - pos) malformed()
    visit(u32(pos + 4, limit = end).toInt(), pos + BOX_HEADER, pos + declared)
    pos += declared
  }
}

private class MovieHeader(
  val timescale: Long,
  val ticks: Long,
)

private suspend fun PictureWalk.movieHeader(
  start: Long,
  end: Long,
): MovieHeader? {
  val long = u8(start, limit = end) == 1
  val timescale = u32(start + if (long) 20 else 12, limit = end)
  val ticks = if (long) u64(start + 24, limit = end) else knownShort(u32(start + 16, limit = end))
  if (ticks == null || ticks <= 0 || timescale == 0L) return null
  return MovieHeader(timescale, ticks)
}

internal fun knownShort(ticks: Long): Long? = ticks.takeIf { it != UNKNOWN_SHORT_DURATION }

internal fun lengthOf(
  ticks: Long,
  timescale: Long,
): Duration {
  val fraction = ((ticks % timescale) * NANOS_PER_SECOND + timescale / 2) / timescale
  return (ticks / timescale).seconds + fraction.nanoseconds
}

internal val MOOV = fourcc("moov")
internal val MVHD = fourcc("mvhd")
internal val MVEX = fourcc("mvex")
internal val TRAK = fourcc("trak")
internal val TKHD = fourcc("tkhd")
internal val MDIA = fourcc("mdia")
internal val HDLR = fourcc("hdlr")
internal val MDHD = fourcc("mdhd")
private val SOUN = fourcc("soun")
internal val VIDE = fourcc("vide")
internal val MINF = fourcc("minf")
internal val STBL = fourcc("stbl")
internal val STSD = fourcc("stsd")
internal val STTS = fourcc("stts")
private val COLR = fourcc("colr")
private val HVCC = fourcc("hvcC")
internal val PASP = fourcc("pasp")
private val NCLX = fourcc("nclx")
private val NCLC = fourcc("nclc")
internal val VISUAL_ENTRIES =
  setOf(fourcc("avc1"), fourcc("avc3"), fourcc("hvc1"), fourcc("hev1"), fourcc("vp09"), fourcc("av01"))

internal const val BOX_HEADER = 8L

private val MAX_SAMPLE_TICKS: Long = MAX_MOVIE_LENGTH.inWholeSeconds * 0xFFFFFFFFL
private const val TRACK_ENABLED = 1L

internal const val STSD_HEADER = 8L
internal const val VISUAL_ENTRY_FIELDS = 78L
private const val FULL_RANGE = 0x80

private const val FIRST_PACKED_LANGUAGE = 0x400
private const val UNKNOWN_SHORT_DURATION = 0xFFFFFFFFL
private const val NANOS_PER_SECOND = 1_000_000_000L

package dev.jordond.filmstrip.media.remux

import dev.jordond.filmstrip.media.MAX_MOVIE_LENGTH
import kotlinx.coroutines.ensureActive
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

internal const val MAX_LACE_FRAMES: Int = 255

private const val NANOS_PER_SECOND: Long = 1_000_000_000L
private const val DEFAULT_TIMESTAMP_SCALE: Long = 1_000_000L
private const val BLOCKS_PER_CANCEL_CHECK: Int = 256

private const val EBML = 0x1A45DFA3L
private const val DOC_TYPE = 0x4282L
private const val SEGMENT = 0x18538067L
private const val INFO = 0x1549A966L
private const val TIMESTAMP_SCALE = 0x2AD7B1L
private const val TRACKS = 0x1654AE6BL
private const val TRACK_ENTRY = 0xAEL
private const val TRACK_NUMBER = 0xD7L
private const val TRACK_TYPE = 0x83L
private const val CODEC_ID = 0x86L
private const val CODEC_PRIVATE = 0x63A2L
private const val CODEC_DELAY = 0x56AAL
private const val FLAG_DEFAULT = 0x88L
private const val LANGUAGE = 0x22B59CL
private const val LANGUAGE_BCP47 = 0x22B59DL
private const val DEFAULT_DURATION = 0x23E383L
private const val VIDEO = 0xE0L
private const val PIXEL_WIDTH = 0xB0L
private const val PIXEL_HEIGHT = 0xBAL
private const val DISPLAY_WIDTH = 0x54B0L
private const val DISPLAY_HEIGHT = 0x54BAL
private const val DISPLAY_UNIT = 0x54B2L
private const val COLOUR = 0x55B0L
private const val MATRIX = 0x55B1L
private const val BITS_PER_CHANNEL = 0x55B2L
private const val RANGE = 0x55B9L
private const val TRANSFER = 0x55BAL
private const val PRIMARIES = 0x55BBL
private const val PROJECTION = 0x7670L
private const val POSE_ROLL = 0x7675L
private const val AUDIO = 0xE1L
private const val SAMPLING_FREQUENCY = 0xB5L
private const val CHANNELS = 0x9FL
private const val BIT_DEPTH = 0x6264L
private const val CONTENT_ENCODINGS = 0x6D80L
private const val CONTENT_ENCODING = 0x6240L
private const val CONTENT_ENCODING_TYPE = 0x5033L
private const val CONTENT_COMPRESSION = 0x5034L
private const val CONTENT_COMP_ALGO = 0x4254L
private const val CONTENT_COMP_SETTINGS = 0x4255L
private const val CONTENT_ENCRYPTION = 0x5035L
private const val CLUSTER = 0x1F43B675L
private const val CLUSTER_TIMESTAMP = 0xE7L
private const val SIMPLE_BLOCK = 0xA3L
private const val BLOCK_GROUP = 0xA0L
private const val BLOCK = 0xA1L
private const val BLOCK_DURATION = 0x9BL
private const val REFERENCE_BLOCK = 0xFBL
private const val DISCARD_PADDING = 0x75A2L

private val LEVEL_ONE_IDS =
  setOf(0x114D9B74L, INFO, TRACKS, CLUSTER, 0x1C53BB6BL, 0x1254C367L, 0x1941A469L, 0x1043A770L, SEGMENT, EBML)

internal suspend fun demuxMatroska(
  source: Source,
  into: RemuxSink,
  withPayloads: Boolean,
) {
  MatroskaDemux(EbmlReader(source), into, withPayloads).run()
}

private class Frame(
  val track: Int,
  val pts: Long,
  val payloadSize: Long,
  val head: ByteArray?,
)

private class MatroskaDemux(
  private val reader: EbmlReader,
  private val into: RemuxSink,
  private val withPayloads: Boolean,
) {
  private var timestampScale = DEFAULT_TIMESTAMP_SCALE
  private var tracks: List<RemuxTrack>? = null
  private val byNumber = HashMap<Long, Int>()
  private var samples = 0L
  private var blocks = 0
  private var headTaken = BooleanArray(0)

  suspend fun run() {
    header()
    val segment = reader.readId()
    if (segment != SEGMENT) malformedRemux("no Segment after the EBML header")
    val size = reader.readSize()
    val end = if (size == UNKNOWN_SIZE) Long.MAX_VALUE else reader.position + size
    while (reader.position < end) {
      val id = reader.readId() ?: if (size == UNKNOWN_SIZE) break else malformedRemux("truncated")
      val childSize = reader.readSize()
      if (childSize != UNKNOWN_SIZE && reader.position + childSize > end) malformedRemux("child past the Segment")
      when (id) {
        INFO -> {
          info(childSize)
        }
        TRACKS -> {
          readTracks(childSize)
        }
        CLUSTER -> {
          cluster(childSize)
        }
        else -> {
          if (childSize == UNKNOWN_SIZE) malformedRemux("unknown size on a skipped element")
          reader.skip(childSize)
        }
      }
    }
    if (tracks == null) malformedRemux("no Tracks")
  }

  private fun header() {
    if (reader.readId() != EBML) malformedRemux("not a Matroska or WebM file")
    var docType = ""
    reader.master(reader.readSize()) { id, size -> if (id == DOC_TYPE) docType = reader.readString(size) }
    if (docType != "matroska" && docType != "webm") malformedRemux("DocType $docType")
  }

  private fun info(size: Long) {
    if (tracks != null) malformedRemux("Info after Tracks")
    reader.master(size) { id, childSize ->
      if (id == TIMESTAMP_SCALE) {
        timestampScale = unsigned(childSize)
        if (timestampScale <= 0) malformedRemux("TimestampScale $timestampScale")
      }
    }
  }

  private fun unsigned(size: Long): Long {
    val value = reader.readUInt(size)
    if (value < 0) malformedRemux("integer past 63 bits")
    return value
  }

  private suspend fun readTracks(size: Long) {
    if (tracks != null) malformedRemux("two Tracks elements")
    val found = ArrayList<RemuxTrack>()
    var entries = 0
    reader.master(size) { id, entrySize ->
      if (id == TRACK_ENTRY) {
        if (++entries > MAX_TRACKS) malformedRemux("more than $MAX_TRACKS tracks")
        trackEntry(entrySize)?.let { track ->
          if (byNumber.put(track.number, found.size) != null) malformedRemux("track number ${track.number} twice")
          found += track
        }
      }
    }
    tracks = found
    headTaken = BooleanArray(found.size)
    into.tracks(found)
  }

  private fun trackEntry(size: Long): RemuxTrack? {
    var number = 0L
    var type = 0L
    var codecId = ""
    var codecPrivate = ByteArray(0)
    var delay = 0L
    var isDefault = true
    var language: String? = null
    var bcp47: String? = null
    var defaultDuration: Long? = null
    var video: RemuxVideo? = null
    var audio: RemuxAudio? = null
    var strip = ByteArray(0)
    var refusal: String? = null
    reader.master(size) { id, childSize ->
      when (id) {
        TRACK_NUMBER -> {
          number = unsigned(childSize)
        }
        TRACK_TYPE -> {
          type = unsigned(childSize)
        }
        CODEC_ID -> {
          codecId = reader.readString(childSize)
        }
        CODEC_PRIVATE -> {
          codecPrivate = reader.readBytes(childSize)
        }
        CODEC_DELAY -> {
          delay = unsigned(childSize)
          if (delay > MAX_MOVIE_LENGTH.inWholeNanoseconds) malformedRemux("CodecDelay past the limit")
        }
        FLAG_DEFAULT -> {
          isDefault = unsigned(childSize) != 0L
        }
        LANGUAGE -> {
          language = reader.readString(childSize)
        }
        LANGUAGE_BCP47 -> {
          bcp47 = reader.readString(childSize)
        }
        DEFAULT_DURATION -> {
          val nanos = unsigned(childSize)
          if (nanos > MAX_MOVIE_LENGTH.inWholeNanoseconds) malformedRemux("DefaultDuration past the limit")
          defaultDuration = nanos
        }
        VIDEO -> {
          video = videoOf(childSize)
        }
        AUDIO -> {
          audio = audioOf(childSize)
        }
        CONTENT_ENCODINGS -> {
          reader.master(childSize) { encodingId, encodingSize ->
            if (encodingId == CONTENT_ENCODING) {
              val encoding = contentEncoding(encodingSize)
              if (encoding.refusal != null) refusal = encoding.refusal
              if (encoding.strip != null) strip = encoding.strip
            }
          }
        }
      }
    }
    val kind =
      when (type) {
        1L -> RemuxKind.Video
        2L -> RemuxKind.Audio
        else -> return null
      }
    refusal?.let { refuseRemux(it) }
    if (number <= 0 || codecId.isEmpty()) malformedRemux("a track with no number or codec")
    if (codecId == "A_OPUS") opusPreSkipOf(codecPrivate)?.let { delay = it * NANOS_PER_SECOND / OPUS_RATE }
    val scale = gcd(timestampScale, NANOS_PER_SECOND)
    val timescale = NANOS_PER_SECOND / scale
    return RemuxTrack(
      number = number,
      kind = kind,
      codecId = codecId,
      codecPrivate = codecPrivate,
      codecDelayNanos = delay,
      isDefault = isDefault,
      language = threeLetters(bcp47) ?: threeLetters(language),
      timescale = timescale,
      defaultDuration = defaultDuration?.let { nanosToTicks(it, timescale) },
      video = if (kind == RemuxKind.Video) video ?: malformedRemux("a video track with no Video") else null,
      audio = if (kind == RemuxKind.Audio) audio ?: RemuxAudio(8000.0, 1, null) else null,
      headerStrip = strip,
    )
  }

  private class Encoding(
    val refusal: String?,
    val strip: ByteArray?,
  )

  private fun contentEncoding(size: Long): Encoding {
    var type = 0L
    var algo = -1L
    var settings: ByteArray? = null
    var encrypted = false
    var compressed = false
    reader.master(size) { id, childSize ->
      when (id) {
        CONTENT_ENCODING_TYPE -> {
          type = unsigned(childSize)
        }
        CONTENT_COMPRESSION -> {
          compressed = true
          reader.master(childSize) { innerId, innerSize ->
            when (innerId) {
              CONTENT_COMP_ALGO -> algo = unsigned(innerSize)
              CONTENT_COMP_SETTINGS -> settings = reader.readBytes(innerSize)
            }
          }
        }
        CONTENT_ENCRYPTION -> {
          encrypted = true
        }
      }
    }
    return when {
      encrypted || type == 1L -> Encoding("Apple's remux does not read encrypted Matroska tracks", null)
      !compressed -> Encoding(null, null)
      algo == 3L -> Encoding(null, settings ?: ByteArray(0))
      else -> Encoding("Apple's remux does not read ${compressionName(algo)} compressed Matroska tracks", null)
    }
  }

  private fun compressionName(algo: Long): String =
    when (algo) {
      0L, -1L -> "zlib"
      1L -> "bzlib"
      2L -> "lzo"
      else -> "content encoding $algo"
    }

  private fun videoOf(size: Long): RemuxVideo {
    var width = 0L
    var height = 0L
    var displayWidth = 0L
    var displayHeight = 0L
    var displayUnit = 0L
    var colour: RemuxColour? = null
    var roll: Double? = null
    reader.master(size) { id, childSize ->
      when (id) {
        PIXEL_WIDTH -> {
          width = unsigned(childSize)
        }
        PIXEL_HEIGHT -> {
          height = unsigned(childSize)
        }
        DISPLAY_WIDTH -> {
          displayWidth = unsigned(childSize)
        }
        DISPLAY_HEIGHT -> {
          displayHeight = unsigned(childSize)
        }
        DISPLAY_UNIT -> {
          displayUnit = unsigned(childSize)
        }
        COLOUR -> {
          colour = colourOf(childSize)
        }
        PROJECTION -> {
          reader.master(childSize) { innerId, innerSize ->
            if (innerId ==
              POSE_ROLL
            ) {
              roll = reader.readFloat(innerSize)
            }
          }
        }
      }
    }
    if (width !in 1..MAX_PICTURE_SIDE || height !in 1..MAX_PICTURE_SIDE) malformedRemux("a $width x $height picture")
    val useDisplay = displayUnit == 0L && displayWidth in 1..MAX_PICTURE_SIDE && displayHeight in 1..MAX_PICTURE_SIDE
    return RemuxVideo(
      pixelWidth = width.toInt(),
      pixelHeight = height.toInt(),
      displayWidth = if (useDisplay) displayWidth.toInt() else width.toInt(),
      displayHeight = if (useDisplay) displayHeight.toInt() else height.toInt(),
      colour = colour,
      rollDegrees = roll,
    )
  }

  private fun colourOf(size: Long): RemuxColour {
    var matrix: Int? = null
    var transfer: Int? = null
    var primaries: Int? = null
    var range: Boolean? = null
    var bits: Int? = null
    reader.master(size) { id, childSize ->
      when (id) {
        MATRIX -> {
          matrix = unsigned(childSize).toInt()
        }
        TRANSFER -> {
          transfer = unsigned(childSize).toInt()
        }
        PRIMARIES -> {
          primaries = unsigned(childSize).toInt()
        }
        BITS_PER_CHANNEL -> {
          bits = unsigned(childSize).toInt()
        }
        RANGE -> {
          range =
            unsigned(childSize).let {
              if (it == 2L) {
                true
              } else if (it == 1L) {
                false
              } else {
                null
              }
            }
        }
      }
    }
    return RemuxColour(matrix, transfer, primaries, range, bits)
  }

  private fun audioOf(size: Long): RemuxAudio {
    var rate = 8000.0
    var channels = 1L
    var depth: Int? = null
    reader.master(size) { id, childSize ->
      when (id) {
        SAMPLING_FREQUENCY -> rate = reader.readFloat(childSize)
        CHANNELS -> channels = unsigned(childSize)
        BIT_DEPTH -> depth = unsigned(childSize).toInt()
      }
    }
    if (channels !in 1..MAX_CHANNELS) malformedRemux("$channels audio channels")
    return RemuxAudio(rate, channels.toInt(), depth)
  }

  private suspend fun cluster(size: Long) {
    coroutineContext.ensureActive()
    if (tracks == null) malformedRemux("a Cluster before Tracks")
    val unknown = size == UNKNOWN_SIZE
    val end = if (unknown) Long.MAX_VALUE else reader.position + size
    reader.enter()
    var timestamp = 0L
    while (reader.position < end) {
      val id = reader.readId() ?: if (unknown) break else malformedRemux("truncated")
      if (unknown && id in LEVEL_ONE_IDS) {
        reader.pushBack(id)
        break
      }
      val childSize = reader.readSize()
      if (childSize == UNKNOWN_SIZE || (!unknown && reader.position + childSize > end)) {
        malformedRemux("child past its Cluster")
      }
      when (id) {
        CLUSTER_TIMESTAMP -> timestamp = boundedUnits(unsigned(childSize), "a Cluster timestamp")
        SIMPLE_BLOCK -> block(childSize, timestamp, true, null)
        BLOCK_GROUP -> group(childSize, timestamp)
        else -> reader.skip(childSize)
      }
      if (++blocks % BLOCKS_PER_CANCEL_CHECK == 0) coroutineContext.ensureActive()
    }
    reader.leave()
  }

  private suspend fun group(
    size: Long,
    clusterTimestamp: Long,
  ) {
    val pending = ArrayList<Frame>()
    var flagsKey = true
    var duration: Long? = null
    var padding = 0L
    reader.master(size) { id, childSize ->
      when (id) {
        BLOCK -> block(childSize, clusterTimestamp, false, pending)
        BLOCK_DURATION -> duration = boundedUnits(unsigned(childSize), "a BlockDuration")
        REFERENCE_BLOCK -> flagsKey = false
        DISCARD_PADDING -> padding = boundedNanos(reader.readSInt(childSize), "DiscardPadding")
      }
    }
    if (withPayloads) return
    val count = pending.size
    pending.forEachIndexed { index, frame ->
      val track = tracks!![frame.track]
      val ticks = duration?.let { divideNearest(it * ticksPerUnit(), count) }
      into.packet(
        RemuxPacket(
          frame.track,
          frame.pts,
          ticks,
          flagsKey,
          track.headerStrip,
          frame.payloadSize,
          if (index == count - 1) padding else 0,
          head = frame.head,
        ),
        null,
      )
    }
  }

  private suspend fun block(
    size: Long,
    clusterTimestamp: Long,
    simple: Boolean,
    pending: MutableList<Frame>?,
  ) {
    val end = reader.position + size
    val number = reader.readVint().first
    val relative = reader.readUInt(2).toShort().toLong()
    val flags = reader.byte()
    val sizes = frameSizes((flags shr 1) and 3, end)
    val index = byNumber[number]
    if (index == null) {
      reader.skip(end - reader.position)
      return
    }
    val track = tracks!![index]
    samples += sizes.size
    if (samples > MAX_SAMPLES) malformedRemux("more than $MAX_SAMPLES samples")
    val base = ticksOf(clusterTimestamp + relative) - delayTicks(track)
    sizes.forEachIndexed { k, payloadSize ->
      if (payloadSize + track.headerStrip.size > MAX_FRAME_BYTES) malformedRemux("a frame past $MAX_FRAME_BYTES bytes")
      val pts = base + k * (track.defaultDuration ?: 0)
      if (pending != null && !withPayloads) {
        pending += Frame(index, pts, payloadSize, headOf(index, track, payloadSize))
      } else if (withPayloads) {
        val key = !simple || (flags and 0x80) != 0
        val packet = RemuxPacket(index, pts, null, key, track.headerStrip, payloadSize, 0)
        val limited = reader.payload(payloadSize)
        into.packet(packet, limited.buffered())
        limited.drain()
      } else {
        val key = !simple || (flags and 0x80) != 0
        val head = headOf(index, track, payloadSize)
        into.packet(RemuxPacket(index, pts, null, key, track.headerStrip, payloadSize, 0, head = head), null)
      }
    }
  }

  private fun headOf(
    index: Int,
    track: RemuxTrack,
    payloadSize: Long,
  ): ByteArray? {
    val wanted = !headTaken[index] && track.codecId in HEAD_CODECS
    val taken = if (wanted) reader.readBytes(minOf(payloadSize, HEAD_BYTES.toLong())) else null
    reader.skip(payloadSize - (taken?.size ?: 0))
    if (wanted) headTaken[index] = true
    return taken
  }

  private fun boundedUnits(
    units: Long,
    what: String,
  ): Long {
    if (units > MAX_MOVIE_LENGTH.inWholeNanoseconds / timestampScale) {
      malformedRemux("$what past ${MAX_MOVIE_LENGTH.inWholeDays} days")
    }
    return units
  }

  private fun boundedNanos(
    nanos: Long,
    what: String,
  ): Long {
    if (nanos !in -MAX_MOVIE_LENGTH.inWholeNanoseconds..MAX_MOVIE_LENGTH.inWholeNanoseconds) {
      malformedRemux("$what past ${MAX_MOVIE_LENGTH.inWholeDays} days")
    }
    return nanos
  }

  private fun ticksOf(units: Long): Long {
    val limit = MAX_MOVIE_LENGTH.inWholeNanoseconds / timestampScale
    if (units != 0L && abs(units) > limit) malformedRemux("a timestamp past ${MAX_MOVIE_LENGTH.inWholeDays} days")
    return units * ticksPerUnit()
  }

  private fun delayTicks(track: RemuxTrack): Long = nanosToTicks(track.codecDelayNanos, track.timescale)

  private fun ticksPerUnit(): Long = timestampScale / gcd(timestampScale, NANOS_PER_SECOND)

  private fun frameSizes(
    lacing: Int,
    end: Long,
  ): List<Long> {
    if (lacing == 0) return listOf(remaining(end))
    val count = reader.byte() + 1
    if (count > MAX_LACE_FRAMES) malformedRemux("a lace of $count frames")
    val sizes = ArrayList<Long>(count)
    when (lacing) {
      1 -> {
        repeat(count - 1) {
          var frame = 0L
          do {
            val step = reader.byte()
            frame += step
            if (reader.position > end) malformedRemux("lace past its block")
          } while (step == 255)
          sizes += frame
        }
      }
      3 -> {
        if (count > 1) {
          var previous = reader.readVint().first
          sizes += previous
          repeat(count - 2) {
            val (raw, length) = reader.readVint()
            previous += raw - ((1L shl (7 * length - 1)) - 1)
            sizes += previous
          }
        }
      }
      else -> {
        val total = remaining(end)
        if (total % count != 0L) malformedRemux("fixed lace that does not divide its block")
        repeat(count - 1) { sizes += total / count }
      }
    }
    if (sizes.any { it < 0 }) malformedRemux("a negative lace size")
    val last = remaining(end) - sizes.sum()
    if (last < 0) malformedRemux("lace past its block")
    sizes += last
    return sizes
  }

  private fun remaining(end: Long): Long =
    (end - reader.position).also {
      if (it <
        0
      ) {
        malformedRemux("block header past its size")
      }
    }
}

private const val MAX_CHANNELS: Long = 255

private fun gcd(
  a: Long,
  b: Long,
): Long = if (b == 0L) a else gcd(b, a % b)

private fun threeLetters(value: String?): String? =
  value?.takeIf { it.length == 3 && it.all { c -> c in 'a'..'z' } && it != "und" }

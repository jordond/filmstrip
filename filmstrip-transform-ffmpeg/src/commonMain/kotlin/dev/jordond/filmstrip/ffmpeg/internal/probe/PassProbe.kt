package dev.jordond.filmstrip.ffmpeg.internal.probe

import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.internal.lowering.seconds
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

/**
 * How far past a pass's end its packets are listed.
 *
 * The listing has to reach the packet that proves the last one under the end, and audio muxed ahead of the picture
 * by more than this leaves the end unproven.
 */
internal val PASS_PROBE_MARGIN: Duration = 1_100.milliseconds

/**
 * How many pictures an H.264 or HEVC stream may hold back before it shows one, the most either codec allows.
 */
internal const val MAX_REORDER: Int = 16

/**
 * The most packets a second, over every stream of a file, a pass listing holds.
 */
internal const val MAX_PASS_PACKET_RATE: Int = 1_000

/**
 * How many packets a listing of a pass ending at source time [end] holds at most.
 *
 * Every packet a listing prints sits between the file's start and [PASS_PROBE_MARGIN] past [end], so the cap is that
 * span at [MAX_PASS_PACKET_RATE]. A listing that prints more is stopped and proves nothing.
 */
internal fun passPacketCap(end: Duration): Int =
  ceil((end + PASS_PROBE_MARGIN).coerceAtLeast(Duration.ZERO).toDouble(DurationUnit.SECONDS) * MAX_PASS_PACKET_RATE)
    .toInt()

/**
 * What a pass packet listing stopped at its deadline was doing.
 */
internal const val PASS_PACKET_READ: String = "pass packet read"

/**
 * One packet of a pass listing, timed on the list's own clock.
 *
 * @property stream The index of the stream the packet belongs to.
 * @property pts When the packet shows, or null when it names no time.
 * @property dts When the packet decodes, or null when it names no time.
 * @property duration How long the packet shows for, or null when it names no length.
 */
internal class PassPacket(
  val isVideo: Boolean,
  val stream: Int,
  val pts: Duration?,
  val dts: Duration?,
  val duration: Duration?,
  val isKey: Boolean,
)

/**
 * What a listing proves about a list entry.
 *
 * @property landed Whether the entry's first picture packet is a key frame at or before the opening.
 * @property outpoint The list time just past the last packet the pass needs, or null when the listing proves none.
 * @property pictureEnd The list time the file's picture ends at when it ends under the pass's end, or null when it
 * runs to the end or the listing cannot tell.
 */
internal class ProvenEntry(
  val landed: Boolean,
  val outpoint: Duration?,
  val pictureEnd: Duration? = null,
)

/**
 * How a list entry's clock sits against the file and the source.
 *
 * @property inpoint The file timestamp the entry seeks to, or null when it opens at the file's start.
 * @property base The file timestamp the list counts from.
 * @property origin The source time the list counts from.
 */
internal class PassListing private constructor(
  val inpoint: Duration?,
  val base: Duration,
  val origin: Duration,
) {
  /**
   * The source time [time] as the list counts it.
   */
  fun listed(time: Duration): Duration = time - origin

  /**
   * The pass this listing gives once [proven] is read off its packets.
   */
  fun read(proven: ProvenEntry?): PassRead =
    PassRead(inpoint, proven?.outpoint?.let { base + it }, origin, proven?.pictureEnd?.let { it + origin })

  companion object {
    /**
     * An entry that seeks to [relIn] past [effectiveStart], which the list then counts from.
     */
    fun seeking(
      effectiveStart: Duration,
      relIn: Duration,
    ): PassListing = PassListing(effectiveStart + relIn, effectiveStart + relIn, relIn)

    /**
     * An entry that opens at the file's start. The list counts from [formatStart], which on a discontinuous format
     * sits at or before the [effectiveStart] the source's own clock counts from.
     */
    fun whole(
      formatStart: Duration,
      effectiveStart: Duration,
    ): PassListing = PassListing(null, formatStart, formatStart - effectiveStart)
  }
}

/**
 * What one pass of a looped source reads, proven from the file's packets.
 *
 * @property inpoint The file timestamp the entry seeks to, or null when it opens at the file's start.
 * @property outpoint The file timestamp the entry stops at, or null when it reads to the file's end.
 * @property origin The source time of the entry's first list tick.
 * @property pictureEnd The source time the file's picture ends at when it ends under the pass's end, or null.
 */
internal class PassRead(
  val inpoint: Duration?,
  val outpoint: Duration?,
  val origin: Duration,
  val pictureEnd: Duration? = null,
)

/**
 * The ffprobe call that lists every packet the one entry list at [listPath] hands out up to [end] on the list's
 * clock, and [PASS_PROBE_MARGIN] past it.
 *
 * Reading through the list takes the same demuxer and the same seek an export of that entry takes.
 */
internal fun passProbeArguments(
  toolchain: Toolchain,
  listPath: String,
  end: Duration,
): List<String> =
  listOf(
    toolchain.ffprobe,
    "-v",
    "error",
    "-f",
    "concat",
    "-safe",
    "0",
    "-read_intervals",
    "%" + formatSeconds((end + PASS_PROBE_MARGIN).seconds()),
    "-show_entries",
    "packet=codec_type,stream_index,pts_time,dts_time,duration_time,flags",
    "-of",
    "csv=p=0",
    listPath,
  )

/**
 * Reads the packets out of [output], the listing [passProbeArguments] asks for, in the order ffprobe read them.
 */
internal fun parsePassPackets(output: String): List<PassPacket> =
  output.lineSequence().mapNotNull(::parsePassPacket).toList()

/**
 * The packet one line of [passProbeArguments]'s output lists, or null for a line that names no stream.
 */
internal fun parsePassPacket(line: String): PassPacket? {
  val fields = line.trim().split(',')
  val stream = fields.getOrNull(STREAM_FIELD)?.toIntOrNull() ?: return null
  return PassPacket(
    isVideo = fields[TYPE_FIELD] == "video",
    stream = stream,
    pts = probeSeconds(fields.getOrNull(PTS_FIELD)),
    dts = probeSeconds(fields.getOrNull(DTS_FIELD)),
    duration = probeSeconds(fields.getOrNull(DURATION_FIELD)),
    isKey = fields.getOrNull(FLAGS_FIELD)?.startsWith(KEY_FLAG) == true,
  )
}

/**
 * The stream a pass listing proves an entry for.
 */
internal sealed interface PassStream {
  /**
   * The file's first video stream, the one a looping clip's picture is read from.
   */
  data object Picture : PassStream

  /**
   * An audio stream a looping clip's sound is read from.
   *
   * @property index The stream's index in the file, which the listing names its packets by.
   */
  data class Sound(
    val index: Int,
  ) : PassStream
}

/**
 * What [packets] prove about an entry whose pass reads [stream] from [opening] up to [end], all on the list's clock.
 *
 * The entry lands when the stream's first packet is a key frame showing at or before [opening]. Every audio packet is
 * one.
 *
 * The outpoint is a microsecond past the highest decode time of any stream read up to the stream's last packet under
 * [end], because the list stops an entry at the first packet of any stream at or past its outpoint. That packet is
 * known to be the last when a later packet of the stream decodes at or past [end], or for a stream that names no
 * decode times when [MAX_REORDER] packets of it follow.
 *
 * A file whose picture stops short of [end] hands its last frame's end to the graph as the end of the stream, where a
 * list hands over the next entry's first frame. The picture's end is the latest any picture packet shows until, read
 * when no picture packet in the listing shows at or past [end]. A picture that stops for longer than
 * [PASS_PROBE_MARGIN] and comes back reads as ended. A sound proves no such end.
 */
internal fun provenEntry(
  packets: List<PassPacket>,
  opening: Duration,
  end: Duration,
  stream: PassStream,
): ProvenEntry {
  val index =
    when (stream) {
      PassStream.Picture -> packets.filter { it.isVideo }.minOfOrNull { it.stream }
      is PassStream.Sound -> stream.index.takeIf { index -> packets.any { !it.isVideo && it.stream == index } }
    } ?: return ProvenEntry(false, null)
  val read = packets.withIndex().filter { it.value.stream == index }
  val first = read.first().value
  val firstShows = first.pts
  val landed = first.isKey && firstShows != null && firstShows <= opening
  val outpoint =
    lastUnder(read, end)?.let { last ->
      packets
        .take(last + 1)
        .mapNotNull { it.dts }
        .maxOrNull()
        ?.plus(1.microseconds)
    }
  val pictureEnd = if (stream == PassStream.Picture) pictureEndUnder(read.map { it.value }, end) else null
  return ProvenEntry(landed, outpoint, pictureEnd)
}

// When the last picture packet stops showing, or null when one shows at or past the end or names no time or length.
private fun pictureEndUnder(
  video: List<PassPacket>,
  end: Duration,
): Duration? {
  val shows = video.map { it.pts ?: return null }
  if (shows.any { it >= end }) return null
  val last = video[shows.indexOf(shows.max())]
  return last.duration?.let { shows.max() + it }
}

// The place in the listing of the stream's last packet showing under the end, or null when nothing proves it last.
private fun lastUnder(
  read: List<IndexedValue<PassPacket>>,
  end: Duration,
): Int? {
  val shows = read.map { it.value.pts ?: return null }
  val proof = read.indexOfFirst { packet -> packet.value.dts?.let { it >= end } == true }
  val reach =
    when {
      proof >= 0 -> proof
      read.none { it.value.dts != null } -> shows.size - MAX_REORDER
      else -> return null
    }
  val last = shows.indexOfLast { it < end }
  return read.getOrNull(last)?.index?.takeIf { last < reach }
}

private const val TYPE_FIELD = 0
private const val STREAM_FIELD = 1
private const val PTS_FIELD = 2
private const val DTS_FIELD = 3
private const val DURATION_FIELD = 4
private const val FLAGS_FIELD = 5
private const val KEY_FLAG = "K"

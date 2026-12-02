package dev.jordond.filmstrip.ffmpeg.internal.probe

import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.internal.lowering.seconds
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

internal val PASS_PROBE_MARGIN: Duration = 1_100.milliseconds

internal const val MAX_REORDER: Int = 16

internal const val MAX_PASS_PACKET_RATE: Int = 1_000

internal fun passPacketCap(end: Duration): Int =
  ceil((end + PASS_PROBE_MARGIN).coerceAtLeast(Duration.ZERO).toDouble(DurationUnit.SECONDS) * MAX_PASS_PACKET_RATE)
    .toInt()

internal const val PASS_PACKET_READ: String = "pass packet read"

internal class PassPacket(
  val isVideo: Boolean,
  val stream: Int,
  val pts: Duration?,
  val dts: Duration?,
  val duration: Duration?,
  val isKey: Boolean,
)

internal class ProvenEntry(
  val landed: Boolean,
  val outpoint: Duration?,
  val pictureEnd: Duration? = null,
)

internal class PassListing private constructor(
  val inpoint: Duration?,
  val base: Duration,
  val origin: Duration,
) {
  fun listed(time: Duration): Duration = time - origin

  fun read(proven: ProvenEntry?): PassRead =
    PassRead(inpoint, proven?.outpoint?.let { base + it }, origin, proven?.pictureEnd?.let { it + origin })

  companion object {
    fun seeking(
      effectiveStart: Duration,
      relIn: Duration,
    ): PassListing = PassListing(effectiveStart + relIn, effectiveStart + relIn, relIn)

    fun whole(
      formatStart: Duration,
      effectiveStart: Duration,
    ): PassListing = PassListing(null, formatStart, formatStart - effectiveStart)
  }
}

internal class PassRead(
  val inpoint: Duration?,
  val outpoint: Duration?,
  val origin: Duration,
  val pictureEnd: Duration? = null,
)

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

internal fun parsePassPackets(output: String): List<PassPacket> =
  output.lineSequence().mapNotNull(::parsePassPacket).toList()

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

internal sealed interface PassStream {
  data object Picture : PassStream

  data class Sound(
    val index: Int,
  ) : PassStream
}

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

private fun pictureEndUnder(
  video: List<PassPacket>,
  end: Duration,
): Duration? {
  val shows = video.map { it.pts ?: return null }
  if (shows.any { it >= end }) return null
  val last = video[shows.indexOf(shows.max())]
  return last.duration?.let { shows.max() + it }
}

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

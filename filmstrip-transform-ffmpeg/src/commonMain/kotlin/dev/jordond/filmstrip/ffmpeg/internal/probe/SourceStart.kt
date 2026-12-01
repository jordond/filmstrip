package dev.jordond.filmstrip.ffmpeg.internal.probe

import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

/**
 * Where a file's timestamps begin, as ffprobe reports them.
 *
 * @property isDiscontinuous Whether ffmpeg counts the file's start from the streams an input reads.
 * @property format The container's start, zero when it names none.
 * @property video The first video stream's start, or null when there is no such stream or it names none.
 * @property audio Each audio stream in file order.
 */
internal class SourceStart(
  val isDiscontinuous: Boolean,
  val format: Duration,
  val video: Duration?,
  val audio: List<AudioStart>,
) {
  /**
   * The timestamp ffmpeg takes off every frame of an input that reads these streams of the file.
   *
   * A discontinuous format starts at the earliest stream the input reads, and any other format at the container's
   * start. A discontinuous input whose read streams name no start is left at the container's too.
   *
   * @param readsVideo Whether the input reads the first video stream.
   * @param audioOrdinal The audio stream the input reads, counted from zero, or null when it reads none.
   */
  fun effectiveStart(
    readsVideo: Boolean,
    audioOrdinal: Int?,
  ): Duration {
    if (!isDiscontinuous) return format
    val read = listOfNotNull(video.takeIf { readsVideo }, audioOrdinal?.let { audio.getOrNull(it)?.start })
    return read.minOrNull() ?: format
  }
}

/**
 * Where one audio stream of a file begins, and how finely its clock counts.
 *
 * @property index The stream's index in the file, which a packet listing names it by.
 * @property start The stream's start, or null when it names none.
 * @property countsEverySample Whether the stream's clock ticks at least once a sample, so a packet's timestamp names
 * the sample it opens on. A clock or rate ffprobe does not name reads as false.
 */
internal class AudioStart(
  val index: Int,
  val start: Duration?,
  val countsEverySample: Boolean,
)

/**
 * The demuxers ffmpeg n8.0.1 flags `AVFMT_TS_DISCONT`, by the name ffprobe prints for each.
 */
internal val DISCONTINUOUS_FORMATS: Set<String> =
  setOf("dhav", "dvdvideo", "hls", "live_flv", "m4v", "mpeg", "mpegts", "mpegtsraw", "ogg", "rcwt", "ty")

/**
 * Reads the starts out of `ffprobe` output [output], or null when it holds no format section.
 */
internal fun parseSourceStart(output: String): SourceStart? {
  val sections = parseProbeSections(output)
  val format = sections.firstOrNull { it.name == "FORMAT" } ?: return null
  val streams = sections.filter { it.name == "STREAM" }
  return SourceStart(
    isDiscontinuous = format["format_name"].orEmpty().split(',').any { it in DISCONTINUOUS_FORMATS },
    format = format.startTime() ?: Duration.ZERO,
    video = streams.firstOrNull { it["codec_type"] == "video" }?.startTime(),
    audio =
      streams.filter { it["codec_type"] == "audio" }.mapNotNull { stream ->
        stream["index"]?.toIntOrNull()?.let { AudioStart(it, stream.startTime(), stream.countsEverySample()) }
      },
  )
}

// A time base of num/den ticks at least once a sample when num * rate <= den.
private fun ProbeSection.countsEverySample(): Boolean {
  val rate = this["sample_rate"]?.toLongOrNull()?.takeIf { it > 0 } ?: return false
  val parts = this["time_base"]?.split('/') ?: return false
  val num = parts.getOrNull(0)?.toLongOrNull()?.takeIf { it > 0 } ?: return false
  val den = parts.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 } ?: return false
  return num * rate <= den
}

private fun ProbeSection.startTime(): Duration? = probeSeconds(this["start_time"])

/**
 * A time ffprobe printed as seconds to the microsecond, or null for one it does not know, which it prints as N/A.
 */
internal fun probeSeconds(text: String?): Duration? =
  text?.toDoubleOrNull()?.let { (it * MICROS_PER_SECOND).roundToLong().microseconds }

private const val MICROS_PER_SECOND = 1_000_000

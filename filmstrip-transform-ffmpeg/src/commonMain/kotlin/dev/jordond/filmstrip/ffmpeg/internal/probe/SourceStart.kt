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
 * @property audio Each audio stream's start in file order, null for one that names none.
 */
internal class SourceStart(
  val isDiscontinuous: Boolean,
  val format: Duration,
  val video: Duration?,
  val audio: List<Duration?>,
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
    val read = listOfNotNull(video.takeIf { readsVideo }, audioOrdinal?.let(audio::getOrNull))
    return read.minOrNull() ?: format
  }

  /**
   * How much later audio stream [audioOrdinal] sits on an input reading only that stream than on one reading the
   * picture too.
   *
   * It is zero unless the format is discontinuous and the stream starts after the picture does.
   */
  fun audioShift(audioOrdinal: Int): Duration =
    effectiveStart(readsVideo = false, audioOrdinal) - effectiveStart(readsVideo = true, audioOrdinal)
}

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
    audio = streams.filter { it["codec_type"] == "audio" }.map { it.startTime() },
  )
}

private fun ProbeSection.startTime(): Duration? = probeSeconds(this["start_time"])

/**
 * A time ffprobe printed as seconds to the microsecond, or null for one it does not know, which it prints as N/A.
 */
internal fun probeSeconds(text: String?): Duration? =
  text?.toDoubleOrNull()?.let { (it * MICROS_PER_SECOND).roundToLong().microseconds }

private const val MICROS_PER_SECOND = 1_000_000

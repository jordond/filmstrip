package dev.jordond.filmstrip.ffmpeg.internal.probe

import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal class SourceStart(
  val isDiscontinuous: Boolean,
  val format: Duration,
  val video: Duration?,
  val audio: List<AudioStart>,
) {
  fun effectiveStart(
    readsVideo: Boolean,
    audioOrdinal: Int?,
  ): Duration {
    if (!isDiscontinuous) return format
    val read = listOfNotNull(video.takeIf { readsVideo }, audioOrdinal?.let { audio.getOrNull(it)?.start })
    return read.minOrNull() ?: format
  }
}

internal class AudioStart(
  val index: Int,
  val start: Duration?,
  val countsEverySample: Boolean,
)

internal val DISCONTINUOUS_FORMATS: Set<String> =
  setOf("dhav", "dvdvideo", "hls", "live_flv", "m4v", "mpeg", "mpegts", "mpegtsraw", "ogg", "rcwt", "ty")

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

private fun ProbeSection.countsEverySample(): Boolean {
  val rate = this["sample_rate"]?.toLongOrNull()?.takeIf { it > 0 } ?: return false
  val parts = this["time_base"]?.split('/') ?: return false
  val num = parts.getOrNull(0)?.toLongOrNull()?.takeIf { it > 0 } ?: return false
  val den = parts.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 } ?: return false
  return num * rate <= den
}

private fun ProbeSection.startTime(): Duration? = probeSeconds(this["start_time"])

internal fun probeSeconds(text: String?): Duration? =
  text?.toDoubleOrNull()?.let { (it * MICROS_PER_SECOND).roundToLong().microseconds }

private const val MICROS_PER_SECOND = 1_000_000

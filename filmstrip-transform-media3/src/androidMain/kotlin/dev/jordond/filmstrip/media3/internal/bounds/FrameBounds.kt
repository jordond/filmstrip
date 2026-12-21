package dev.jordond.filmstrip.media3.internal.bounds

import dev.jordond.filmstrip.media.MediaSource
import kotlin.time.Duration

internal class FrameBounds(
  val samples: List<Duration>,
  val end: Duration,
) {
  init {
    require(samples.isNotEmpty() && end > samples.last()) { "end ($end) must come after the last sample" }
  }
}

internal class AudioPreroll(
  val unit: Duration,
  val encoderDelay: Duration,
) {
  val opens: Duration get() = if (unit == Duration.ZERO) Duration.ZERO else unit - encoderDelay
}

internal data class ClipWindow(
  val source: MediaSource,
  val start: Duration,
  val end: Duration,
)

internal data class AudioWindow(
  val source: MediaSource,
  val start: Duration,
  val audioOrdinal: Int,
)

package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import kotlin.time.Duration

internal class ClipOpening(
  val opened: Duration,
  val openedSource: Duration,
)

internal class AudioWindow(
  val start: Duration,
  val openings: Map<ResolvedClip, ClipOpening> = emptyMap(),
  val dropped: List<ResolvedClip> = emptyList(),
) {
  companion object {
    val NONE = AudioWindow(Duration.ZERO)
  }
}

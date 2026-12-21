package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import kotlin.time.Duration

internal fun compositionHearing(
  clip: Clip,
  picture: MediaSource,
  frameRate: FrameRate = FrameRate.of(DEFAULT_FRAME_RATE),
): Composition {
  val frame = frameRate.period
  if (checkNotNull(clip.duration) >= frame) return Composition(listOf(Track(listOf(clip))))
  val still = Clip(picture, TimeRange.of(Duration.ZERO, frame))
  return Composition(
    listOf(Track(listOf(still), content = TrackContent.Video), Track(listOf(clip), content = TrackContent.Audio)),
  )
}

private const val DEFAULT_FRAME_RATE = 30

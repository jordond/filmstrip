package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.avfoundation.internal.composition.SdSourceColor
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import kotlin.time.Duration

internal class Placement(
  val clip: ResolvedClip,
  val start: Duration,
  val end: Duration,
  val heldFrom: Duration? = null,
  val sdColor: SdSourceColor? = null,
  val shutterTimes: ShutterTimes? = null,
) {
  fun laying(clip: ResolvedClip): Placement = Placement(clip, start, end, heldFrom, sdColor, shutterTimes)

  fun blurring(times: ShutterTimes?): Placement = Placement(clip, start, end, heldFrom, sdColor, times)
}

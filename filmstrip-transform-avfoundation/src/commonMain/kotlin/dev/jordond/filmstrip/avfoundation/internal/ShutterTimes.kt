package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.avfoundation.internal.time.ticks
import dev.jordond.filmstrip.transform.internal.shutterScale
import kotlin.time.Duration

internal class ShutterTimes(
  private val slotTicks: LongArray,
  private val shown: List<Duration>,
  private val references: List<Duration?>,
) {
  fun scaleAt(
    time: Duration,
    shutter: Duration,
  ): Double? {
    val reached = time.ticks() + 1
    val slot = (slotTicks.indexOfLast { it <= reached }).coerceIn(shown.indices)
    return references[slot]?.let { shutterScale(shutter, shown[slot], it) }
  }
}

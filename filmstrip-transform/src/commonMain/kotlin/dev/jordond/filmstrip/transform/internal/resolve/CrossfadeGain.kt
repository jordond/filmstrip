package dev.jordond.filmstrip.transform.internal.resolve

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.AudioCrossfade
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration

/**
 * The gain one side of a transition contributes over its window, in the window's own time.
 *
 * A [rising] curve is the later side and a falling one the earlier side. [AudioCrossfade.Linear] is a single segment
 * and [AudioCrossfade.EqualPower] is a sine or cosine cut into chords that each sit within
 * [ResolvedGain.PRODUCT_TOLERANCE] of it. [AudioCrossfade.Cut] is two flat segments that meet at half of [length], with
 * the later half owning the middle, so the two sides never sound together and never both fall silent.
 *
 * @param length How long the transition's window is.
 */
@InternalFilmstripApi
public fun crossfadeGainOf(
  curve: AudioCrossfade,
  length: Duration,
  rising: Boolean,
): ResolvedGain {
  val from = if (rising) 0f else 1f
  val to = 1f - from
  return when (curve) {
    AudioCrossfade.Linear -> {
      ResolvedGain(listOf(GainSegment(Duration.ZERO, length, from, to)))
    }
    AudioCrossfade.Cut -> {
      val middle = length / 2
      ResolvedGain(
        listOf(
          GainSegment(Duration.ZERO, middle, from, from),
          GainSegment(middle, length, to, to),
        ),
      )
    }
    AudioCrossfade.EqualPower -> {
      ResolvedGain(
        (0 until EQUAL_POWER_CHORDS).map { step ->
          GainSegment(
            start = chordTime(step, length),
            end = chordTime(step + 1, length),
            startGain = chordGain(step, rising),
            endGain = chordGain(step + 1, rising),
          )
        },
      )
    }
  }
}

private fun chordTime(
  step: Int,
  length: Duration,
): Duration = if (step == EQUAL_POWER_CHORDS) length else length * (step.toDouble() / EQUAL_POWER_CHORDS)

private fun chordGain(
  step: Int,
  rising: Boolean,
): Float {
  val angle = PI / 2 * step / EQUAL_POWER_CHORDS
  return (if (rising) sin(angle) else cos(angle)).toFloat()
}

private const val EQUAL_POWER_CHORDS: Int = 18

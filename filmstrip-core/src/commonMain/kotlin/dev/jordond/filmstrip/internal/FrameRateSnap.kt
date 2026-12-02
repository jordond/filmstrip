package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.FrameRate
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * The frame rate a [measured] frames per second figure stands for.
 *
 * A measurement within 0.005 fps of a whole rate or of an NTSC rate, a thousandth under a whole one, lands on the
 * nearer of the two. Any other lands on the nearest whole rate, so a phone clip averaging 29.87 reads as 30. Returns
 * null for a measurement that is not finite or rounds to no frame a second.
 */
@InternalFilmstripApi
public fun frameRateOf(measured: Double): FrameRate? {
  if (!measured.isFinite()) return null
  val whole = measured.roundToLong()
  if (whole !in 1..Int.MAX_VALUE) return null
  val wholeRate = FrameRate.of(whole.toInt())
  val nominal = (measured * NTSC_STRETCH).roundToLong()
  val ntscRate = if (nominal in 1..NTSC_NOMINAL_MAX) FrameRate.ntsc(nominal.toInt()) else null
  val nearest =
    listOfNotNull(wholeRate, ntscRate)
      .minBy { abs(it.toDouble() - measured) }
  return if (abs(nearest.toDouble() - measured) <= SNAP_TOLERANCE) nearest else wholeRate
}

private const val NTSC_STRETCH = 1.001
private const val NTSC_NOMINAL_MAX = Int.MAX_VALUE / 1000L
private const val SNAP_TOLERANCE = 0.005

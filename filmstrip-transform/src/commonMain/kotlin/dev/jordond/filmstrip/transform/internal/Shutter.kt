package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effect.FULL_SHUTTER
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * The index in [times] of the frame that the motion of the frame at [shown] is measured from, or null when that frame
 * stays sharp.
 *
 * It is the last frame at least [FULL_SHUTTER] before the shown one, within [NEAREST_FRAME_TIE]. A frame before
 * [clipStart], or more than [SHUTTER_REACH] before the shown one, is no reference.
 *
 * @param times A source's frame times in presentation order.
 * @param clipStart Where the clip's trim opens on the source.
 */
@InternalFilmstripApi
public fun shutterReference(
  times: List<Duration>,
  shown: Int,
  clipStart: Duration,
): Int? {
  val time = times[shown]
  var reference = shown - 1
  while (reference >= 0 && time - times[reference] < FULL_SHUTTER - NEAREST_FRAME_TIE) reference--
  return reference.takeIf {
    it >= 0 && times[it] >= clipStart - NEAREST_FRAME_TIE && time - times[it] <= SHUTTER_REACH + NEAREST_FRAME_TIE
  }
}

/**
 * What the motion from the frame at [reference] to the one at [shown] is multiplied by to get the length of the blur
 * a [shutter] leaves.
 */
@InternalFilmstripApi
public fun shutterScale(
  shutter: Duration,
  shown: Duration,
  reference: Duration,
): Double = shutter / (shown - reference)

/**
 * The longest time between a frame and the one its motion is measured from.
 */
@InternalFilmstripApi
public val SHUTTER_REACH: Duration = 100.milliseconds

/**
 * How many samples along the motion the blur averages. They are spread evenly over its whole length, centred on the
 * pixel.
 */
@InternalFilmstripApi
public val SHUTTER_TAPS: Int = 11

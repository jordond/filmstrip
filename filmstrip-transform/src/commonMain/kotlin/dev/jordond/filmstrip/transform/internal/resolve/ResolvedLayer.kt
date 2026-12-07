package dev.jordond.filmstrip.transform.internal.resolve

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.geometry.inWholePixelsOf
import dev.jordond.filmstrip.transform.internal.negotiation.hasPicture

/**
 * How a layer track is drawn over the tracks beneath it.
 *
 * @property rect The part of the output frame the layer covers, already on whole pixels of the natural frame.
 * @property opacity How much of the layer shows, from 0 to 1.
 */
@InternalFilmstripApi
public class ResolvedLayer(
  public val rect: NormalizedRect,
  public val opacity: Float,
) {
  /**
   * The pixels of a [frame] the layer draws into, which a backend scissors each layer clip to.
   */
  public fun pixelRectIn(frame: Size): PixelRect = rect.inWholePixelsOf(frame)
}

/**
 * The output slots this track draws a picture on at [rate], merged into runs.
 *
 * A slot counts when one of the track's clips whose source has a picture covers it. A layer draws nothing outside
 * these, before its start, after its end and over a clip with no picture.
 */
@InternalFilmstripApi
public fun ResolvedTrack.layerSlotsOf(rate: FrameRate): List<LongRange> {
  val runs = mutableListOf<LongRange>()
  clips
    .filter { it.source.hasPicture(it.info) }
    .map { outputSlotsOf(it.span, rate) }
    .filterNot { it.isEmpty() }
    .sortedBy { it.first }
    .forEach { slots ->
      val last = runs.lastOrNull()
      if (last != null && slots.first <= last.last + 1) {
        runs[runs.lastIndex] = last.first..maxOf(last.last, slots.last)
      } else {
        runs += slots
      }
    }
  return runs
}

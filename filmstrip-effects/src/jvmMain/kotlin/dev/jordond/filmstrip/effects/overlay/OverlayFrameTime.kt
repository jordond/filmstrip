package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.WINDOW_CLOCK
import dev.jordond.filmstrip.internal.ratioText
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.picture.PictureCrop
import java.util.Locale

internal class SampledFrame(
  val index: Int,
  val frame: OverlayFrame,
  val drawn: PixelRect,
  val cell: PictureCrop? = null,
)

internal sealed interface Sampling {
  object Still : Sampling

  class Refused(
    val message: String,
  ) : Sampling

  class Sampled(
    val frames: List<SampledFrame>,
  ) : Sampling
}

internal fun OverlayEffect.animationRefusal(
  attributes: Attributes,
  drawnRange: TimeRange,
): String? =
  when {
    animation == null -> null
    attributes.frameRate == null -> ANIMATION_NO_GRID
    drawnRange.endExclusive == null -> ANIMATION_NO_END
    else -> null
  }

internal fun ImageOverlay.sheetRefusal(
  attributes: Attributes,
  drawnRange: TimeRange,
): String? {
  if (sheet == null) return null
  flipbookRefusal(attributes)?.let { return it }
  return if (drawnRange.endExclusive == null || attributes.span.endExclusive == null) FLIPBOOK_NO_END else null
}

internal fun PlacedPicture.sampledFrames(
  attributes: Attributes,
  drawnRange: TimeRange,
): Sampling {
  if (effect.animation == null && flipbook == null) return Sampling.Still
  val rate = attributes.frameRate ?: return Sampling.Refused(ANIMATION_NO_GRID)
  val end = drawnRange.endExclusive ?: return Sampling.Refused(ANIMATION_NO_END)
  val span = attributes.span
  val firstSlot = outputSlotOf(span.start, rate)

  val frames =
    (frameIndexAt(drawnRange.start, span, rate) until frameIndexAt(end, span, rate)).mapNotNull { index ->
      effect.frameWithin(drawnRange, outputSlotTime(firstSlot + index, rate))?.let { frame ->
        val cell = flipbook?.cellOnSlot(drawnRange.start, firstSlot + index, rate)
        SampledFrame(index, frame, drawnRect(placement.animatedBy(frame), attributes.inputSize), cell)
      }
    }
  return if (frames.isEmpty()) Sampling.Still else Sampling.Sampled(frames)
}

/**
 * A value that changes by frame, written as an expression over a frame clock.
 *
 * Each run holds a value from its frame until the next run begins. The expression is a balanced `if` tree, so a long
 * list of runs costs a logarithmic number of comparisons per pixel.
 *
 * @property runs The runs in frame order, the first one starting the list.
 */
@InternalFilmstripApi
public class FrameRuns(
  @InternalFilmstripApi public val runs: List<FrameRun>,
) {
  /**
   * Whether one value holds across every frame, so the expression needs no clock.
   */
  @InternalFilmstripApi
  public val held: Boolean get() = runs.size == 1

  /**
   * The expression for these runs, reading [clock] once.
   *
   * @param clock The expression for the frame index, stored once and read back by the tree.
   */
  @InternalFilmstripApi
  public fun on(clock: String): String {
    if (held) return runs.single().value
    return buildString {
      append("st(0,").append(clock).append(");")
      appendRuns(0, runs.size)
    }
  }

  private fun StringBuilder.appendRuns(
    from: Int,
    until: Int,
  ) {
    if (until - from == 1) {
      append(runs[from].value)
      return
    }
    val middle = (from + until) / 2
    append("if(lt(ld(0),").append(runs[middle].from).append("),")
    appendRuns(from, middle)
    append(',')
    appendRuns(middle, until)
    append(')')
  }
}

/**
 * One run of a [FrameRuns].
 *
 * @property from The first frame of the run.
 * @property value The value, as text an expression reads.
 */
@InternalFilmstripApi
public class FrameRun(
  @InternalFilmstripApi public val from: Int,
  @InternalFilmstripApi public val value: String,
)

internal fun List<SampledFrame>.runsOf(value: (SampledFrame) -> String): FrameRuns {
  val runs = mutableListOf<FrameRun>()
  forEach { sampled ->
    val written = value(sampled)
    if (runs.lastOrNull()?.value != written) runs += FrameRun(sampled.index, written)
  }
  return FrameRuns(runs)
}

internal fun opacityValue(frame: OverlayFrame): String = String.format(Locale.ROOT, OPACITY_FORMAT, frame.opacity)

/**
 * The frame index of a branch, read from the frame's own timestamp.
 */
@InternalFilmstripApi
public fun branchFrameClock(rate: FrameRate): String = "round(t*${rate.ratioText})"

/**
 * The frame index of a branch, read from the timestamp a pixel expression sees.
 */
@InternalFilmstripApi
public fun branchPlaneClock(rate: FrameRate): String = "round(T*${rate.ratioText})"

/**
 * The frame index on the composition timeline, read from the frame's own timestamp.
 *
 * It adds the window clock, so a preview that opens part way in counts from the composition's start.
 */
@InternalFilmstripApi
public fun mergeFrameClock(rate: FrameRate): String =
  "round(t*${rate.ratioText})+round($WINDOW_CLOCK*${rate.ratioText})"

/**
 * The frame index on the composition timeline, read from the timestamp a pixel expression sees.
 *
 * It adds the window clock, so a preview that opens part way in counts from the composition's start.
 */
@InternalFilmstripApi
public fun mergePlaneClock(rate: FrameRate): String =
  "round(T*${rate.ratioText})+round($WINDOW_CLOCK*${rate.ratioText})"

internal const val OPACITY_FORMAT = "%.6f"

internal const val ANIMATION_NO_GRID =
  "An animated overlay is sampled once per output frame, and this composition resolved no frame " +
    "rate to sample it onto. Give the export a frame rate, or drop the animation to draw the " +
    "overlay still."

internal const val FLIPBOOK_NO_END =
  "A sprite sheet is drawn one cell per output frame across the range it is drawn over, and this composition names " +
    "no end for that range. Give the export a duration."

internal const val ANIMATION_NO_END =
  "An animated overlay is sampled across the range it is drawn over, and this composition names no " +
    "end for that range. Give the export a duration, or drop the animation to draw the overlay still."

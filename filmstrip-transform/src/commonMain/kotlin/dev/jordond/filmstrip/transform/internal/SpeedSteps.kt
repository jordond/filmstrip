package dev.jordond.filmstrip.transform.internal

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.sourceLengthOf
import dev.jordond.filmstrip.edit.sourceTimeAfter
import dev.jordond.filmstrip.edit.steadyFactorOf
import dev.jordond.filmstrip.media.FrameRate
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

/**
 * How much timeline one step of a ramped clip's staircase covers, before it is rounded to whole output slots.
 */
@InternalFilmstripApi
public val SPEED_RAMP_STEP: Duration = 100.milliseconds

/**
 * One stretch of a clip played at one factor.
 *
 * Source offsets count from where the clip opens on its source, output offsets from where its span opens on the
 * timeline.
 *
 * @property factor How fast the stretch plays, which is its source length over its output length.
 */
@InternalFilmstripApi
@Poko
public class SpeedStep(
  public val sourceFrom: Duration,
  public val sourceTo: Duration,
  public val outputFrom: Duration,
  public val outputTo: Duration,
  public val factor: Double,
)

/**
 * The stretches of one factor a clip plays through, end to end, which every backend lays its speed from.
 *
 * Every join sits on the clip's [ClipSpeed] curve, so picture and sound meet there on every backend. Between two
 * joins a backend plays at the step's factor, which is the one map from output time to source time AVFoundation,
 * media3, ffmpeg and the browser can all lay.
 */
@InternalFilmstripApi
@Poko
public class SpeedSteps(
  public val steps: List<SpeedStep>,
) {
  init {
    require(steps.isNotEmpty()) { "A clip plays through one or more speed steps." }
  }

  /**
   * The one factor every step plays at, or null when there is more than one step.
   */
  public val constantFactor: Double? get() = steps.singleOrNull()?.factor

  /**
   * How long the steps run on the timeline.
   */
  public val outputLength: Duration get() = steps.last().outputTo

  /**
   * How far into the source the clip is [outputOffset] into its span.
   *
   * An offset before the first step reads back along the first step's factor, and one past the last along the last's.
   */
  public fun sourceOffsetAt(outputOffset: Duration): Duration {
    val step = steps.lastOrNull { it.outputFrom <= outputOffset } ?: steps.first()
    return step.sourceFrom + sourceLengthOf(outputOffset - step.outputFrom, step.factor)
  }

  /**
   * How far into the span the clip reaches [sourceOffset] into its source, the inverse of [sourceOffsetAt].
   */
  public fun outputOffsetAt(sourceOffset: Duration): Duration {
    val step = steps.lastOrNull { it.sourceFrom <= sourceOffset } ?: steps.first()
    return step.outputFrom + outputLengthOf(sourceOffset - step.sourceFrom, step.factor)
  }
}

/**
 * One step that plays [sourceLength] of source at [factor] throughout.
 */
@InternalFilmstripApi
public fun steadySpeedSteps(
  factor: Double,
  sourceLength: Duration,
): SpeedSteps =
  SpeedSteps(
    listOf(SpeedStep(Duration.ZERO, sourceLength, Duration.ZERO, outputLengthOf(sourceLength, factor), factor)),
  )

/**
 * The steps a clip at [speed] plays from [sourceFrom] to [sourceTo] through, on a timeline of [frameRate].
 *
 * A speed that holds one factor over the whole stretch is one step. Otherwise a join falls every [SPEED_RAMP_STEP],
 * rounded to whole slots of [frameRate] counted from the span's opening, and the last step ends where the source does.
 * Neighbouring steps of one factor are one step.
 */
@InternalFilmstripApi
public fun speedStepsOf(
  speed: ClipSpeed,
  sourceFrom: Duration,
  sourceTo: Duration,
  frameRate: FrameRate,
): SpeedSteps {
  val sourceLength = sourceTo - sourceFrom
  val total = outputLengthOf(sourceFrom, sourceTo, speed)
  val whole = steadyFactorOf(speed, sourceFrom, sourceTo)
  if (whole != null) return steadySpeedSteps(whole, sourceLength)
  val stride = (SPEED_RAMP_STEP.toDouble(DurationUnit.SECONDS) * frameRate.toDouble()).roundToLong().coerceAtLeast(1)
  val joins =
    buildList {
      add(Duration.ZERO to Duration.ZERO)
      var index = 1L
      while (true) {
        val output = outputSlotTime(index * stride, frameRate)
        if (output >= total) break
        add(output to sourceTimeAfter(sourceFrom, output, speed) - sourceFrom)
        index++
      }
      add(total to sourceLength)
    }
  val steps = mutableListOf<SpeedStep>()
  joins.zipWithNext().forEach { (start, end) ->
    val factor =
      steadyFactorOf(speed, sourceFrom + start.second, sourceFrom + end.second)
        ?: ((end.second - start.second) / (end.first - start.first))
    val previous = steps.lastOrNull()
    if (previous != null && previous.factor == factor) {
      steps[steps.lastIndex] = SpeedStep(previous.sourceFrom, end.second, previous.outputFrom, end.first, factor)
    } else {
      steps += SpeedStep(start.second, end.second, start.first, end.first, factor)
    }
  }
  return SpeedSteps(steps)
}

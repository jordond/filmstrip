package dev.jordond.filmstrip.edit

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.motion.Easing
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.DurationUnit

/**
 * The speeds a clip can play at, from 32 times slower to 32 times faster.
 *
 * This is AVFoundation's limit on a scaled time range and its pitch algorithm. A [Clip] refuses a speed outside it when
 * built, so no backend ever clamps one.
 */
public val CLIP_SPEED_RANGE: ClosedFloatingPointRange<Double> = (1.0 / 32.0)..32.0

/**
 * Tests a speed against [CLIP_SPEED_RANGE].
 *
 * @return True for a finite speed inside the range. Zero, a negative, NaN and infinity all answer false.
 */
@InternalFilmstripApi
public fun isValidClipSpeed(speed: Double): Boolean = speed.isFinite() && speed in CLIP_SPEED_RANGE

/**
 * How long [sourceLength] of source runs on the timeline when played at [speed].
 *
 * The answer is rounded to the nearest nanosecond, and a speed of 1 hands [sourceLength] back as it is.
 */
@InternalFilmstripApi
public fun outputLengthOf(
  sourceLength: Duration,
  speed: Double,
): Duration =
  if (speed == 1.0) {
    sourceLength
  } else {
    (sourceLength.toDouble(DurationUnit.NANOSECONDS) / speed).nanoseconds
  }

/**
 * How much source plays through [outputLength] of timeline at [speed].
 *
 * The answer is rounded to the nearest nanosecond, and a speed of 1 hands [outputLength] back as it is.
 */
@InternalFilmstripApi
public fun sourceLengthOf(
  outputLength: Duration,
  speed: Double,
): Duration =
  if (speed == 1.0) {
    outputLength
  } else {
    (outputLength.toDouble(DurationUnit.NANOSECONDS) * speed).nanoseconds
  }

/**
 * How far into a clip's trimmed source the frame [outputOffset] into its slot on the timeline comes from.
 *
 * Both offsets are counted from the clip's own opening, so the caller adds where the trim starts.
 */
@InternalFilmstripApi
public fun sourceOffsetAt(
  outputOffset: Duration,
  speed: Double,
): Duration = sourceLengthOf(outputOffset, speed)

/**
 * How many audio frames at [sampleRate] a stretch of [length] holds, to the nearest frame.
 *
 * Every backend pins a clip's audio at a speed to this count rather than to what its stretcher works out.
 */
@InternalFilmstripApi
public fun audioFramesOf(
  length: Duration,
  sampleRate: Int,
): Long = audioFramesOf(length.toDouble(DurationUnit.SECONDS), sampleRate)

/**
 * How many audio frames at [sampleRate] a stretch of [seconds] holds, to the nearest frame.
 *
 * A caller already counting in seconds reads this one, which keeps its figure from passing through a whole nanosecond.
 */
@InternalFilmstripApi
public fun audioFramesOf(
  seconds: Double,
  sampleRate: Int,
): Long = (seconds * sampleRate).roundToLong()

/**
 * How fast a clip plays its trim, either at one factor throughout or along a ramp.
 *
 * A factor of 2.0 runs the source in half the time and 0.5 in twice the time. Every factor sits inside
 * [CLIP_SPEED_RANGE] and audio always keeps its pitch.
 */
@Immutable
public sealed interface ClipSpeed {
  /**
   * One factor for the whole clip.
   *
   * @property factor How fast the trim plays, inside [CLIP_SPEED_RANGE].
   * @throws IllegalArgumentException when [factor] is outside [CLIP_SPEED_RANGE].
   */
  @Immutable
  @Poko
  public class Constant(
    public val factor: Double,
  ) : ClipSpeed {
    init {
      require(isValidClipSpeed(factor)) {
        "A clip's speed is from ${CLIP_SPEED_RANGE.start} to ${CLIP_SPEED_RANGE.endInclusive}, got $factor."
      }
    }
  }

  /**
   * A factor that moves from point to point along the source.
   *
   * Before the first point the clip plays at its factor, and after the last at that one. Between two points the factor
   * moves from the first one's to the second one's, paced by the first one's [SpeedPoint.easing].
   *
   * @property points Two or more points, in order of [SpeedPoint.at], no two at the same time.
   * @throws IllegalArgumentException when [points] holds fewer than two, or two of them are out of order or at the same
   * time.
   */
  @Immutable
  @Poko
  public class Ramp(
    public val points: List<SpeedPoint>,
  ) : ClipSpeed {
    init {
      require(points.size >= 2) { "A speed ramp needs two or more points, got ${points.size}." }
      points.zipWithNext().forEach { (before, after) ->
        require(after.at > before.at) {
          "A speed ramp's points are in order of their time, got ${after.at} after ${before.at}."
        }
      }
    }
  }

  public companion object {
    /**
     * The trim played as it was recorded.
     */
    public val Normal: Constant = Constant(1.0)
  }
}

/**
 * One point of a [ClipSpeed.Ramp].
 *
 * @property at Where on the source this point sits, on the same clock as [Clip.trim]. Zero or later.
 * @property factor How fast the clip plays at [at], inside [CLIP_SPEED_RANGE].
 * @property easing How the factor moves from this point to the next one.
 * @throws IllegalArgumentException when [at] is negative or [factor] is outside [CLIP_SPEED_RANGE].
 */
@Immutable
@Poko
public class SpeedPoint(
  public val at: Duration,
  public val factor: Double,
  public val easing: Easing = Easing.Linear,
) {
  init {
    require(!at.isNegative()) { "A speed point sits on the source at zero or later, got $at." }
    require(isValidClipSpeed(factor)) {
      "A speed point's factor is from ${CLIP_SPEED_RANGE.start} to ${CLIP_SPEED_RANGE.endInclusive}, got $factor."
    }
  }
}

/**
 * How long the source from [sourceFrom] to [sourceTo] runs on the timeline when played at [speed].
 *
 * Both are source times. The answer is rounded to the nearest nanosecond. A [ClipSpeed.Constant] reads the same figure
 * as the bare length played at its factor.
 */
@InternalFilmstripApi
public fun outputLengthOf(
  sourceFrom: Duration,
  sourceTo: Duration,
  speed: ClipSpeed,
): Duration =
  when (speed) {
    is ClipSpeed.Constant -> outputLengthOf(sourceTo - sourceFrom, speed.factor)
    is ClipSpeed.Ramp -> (speed.outputSeconds(sourceFrom.seconds(), sourceTo.seconds()) * NANOS_PER_SECOND).nanoseconds
  }

/**
 * The source time a clip playing at [speed] reaches after [outputLength] of timeline from [sourceFrom].
 *
 * The inverse of [outputLengthOf], to the nearest nanosecond.
 */
@InternalFilmstripApi
public fun sourceTimeAfter(
  sourceFrom: Duration,
  outputLength: Duration,
  speed: ClipSpeed,
): Duration =
  when (speed) {
    is ClipSpeed.Constant -> sourceFrom + sourceLengthOf(outputLength, speed.factor)
    is ClipSpeed.Ramp -> speed.sourceAfter(sourceFrom, outputLength)
  }

/**
 * The one factor [speed] plays at between [sourceFrom] and [sourceTo], or null when it changes there.
 */
@InternalFilmstripApi
public fun steadyFactorOf(
  speed: ClipSpeed,
  sourceFrom: Duration,
  sourceTo: Duration,
): Double? =
  when (speed) {
    is ClipSpeed.Constant -> speed.factor
    is ClipSpeed.Ramp -> speed.pieces().firstOrNull { it.covers(sourceFrom, sourceTo) }?.steadyFactor
  }

private class RampPiece(
  val from: Double,
  val to: Double,
  val startFactor: Double,
  val endFactor: Double,
  val easing: Easing,
) {
  val steadyFactor: Double? get() = startFactor.takeIf { it == endFactor }

  fun factorAt(seconds: Double): Double =
    if (startFactor == endFactor) {
      startFactor
    } else {
      startFactor + (endFactor - startFactor) * easing.pacedExactly((seconds - from) / (to - from))
    }

  fun outputSeconds(
    a: Double,
    b: Double,
  ): Double {
    val steady = steadyFactor
    if (steady != null) return (b - a) / steady
    val width = (b - a) / SIMPSON_STEPS
    var sum = 1 / factorAt(a) + 1 / factorAt(b)
    for (index in 1 until SIMPSON_STEPS) {
      sum += (if (index % 2 == 1) 4 else 2) / factorAt(a + index * width)
    }
    return sum * width / 3
  }

  fun covers(
    sourceFrom: Duration,
    sourceTo: Duration,
  ): Boolean = sourceFrom.seconds() >= from && sourceTo.seconds() <= to
}

private fun ClipSpeed.Ramp.pieces(): List<RampPiece> =
  buildList {
    val first = points.first()
    val last = points.last()
    add(RampPiece(Double.NEGATIVE_INFINITY, first.at.seconds(), first.factor, first.factor, Easing.Linear))
    points.zipWithNext().forEach { (start, end) ->
      add(RampPiece(start.at.seconds(), end.at.seconds(), start.factor, end.factor, start.easing))
    }
    add(RampPiece(last.at.seconds(), Double.POSITIVE_INFINITY, last.factor, last.factor, Easing.Linear))
  }

private fun ClipSpeed.Ramp.outputSeconds(
  from: Double,
  to: Double,
): Double {
  if (to <= from) return if (to == from) 0.0 else -outputSeconds(to, from)
  return pieces().sumOf { piece ->
    val a = maxOf(from, piece.from)
    val b = minOf(to, piece.to)
    if (b > a) piece.outputSeconds(a, b) else 0.0
  }
}

private fun ClipSpeed.Ramp.sourceAfter(
  sourceFrom: Duration,
  outputLength: Duration,
): Duration {
  val target = outputLength.seconds()
  if (target <= 0.0) return sourceFrom
  val from = sourceFrom.seconds()
  var played = 0.0
  for (piece in pieces()) {
    if (piece.to <= from) continue
    val a = maxOf(from, piece.from)
    val steady = piece.steadyFactor
    val whole = if (piece.to.isInfinite()) Double.POSITIVE_INFINITY else piece.outputSeconds(a, piece.to)
    if (played + whole >= target) {
      val left = target - played
      if (steady != null) return (a + left * steady).secondsToDuration()
      return bisect(a, piece.to) { piece.outputSeconds(a, it) < left }.secondsToDuration()
    }
    played += whole
  }
  error("A ramp's last piece runs forever.")
}

private inline fun bisect(
  low: Double,
  high: Double,
  isBefore: (Double) -> Boolean,
): Double {
  var below = low
  var above = high
  repeat(BISECTION_STEPS) {
    val middle = (below + above) / 2
    if (isBefore(middle)) below = middle else above = middle
  }
  return (below + above) / 2
}

private fun Easing.pacedExactly(progress: Double): Double {
  val t = progress.coerceIn(0.0, 1.0)
  return when (this) {
    Easing.Linear -> t
    Easing.EaseIn -> t * t
    Easing.EaseOut -> t * (2.0 - t)
    Easing.EaseInOut -> if (t < 0.5) 2.0 * t * t else (4.0 - 2.0 * t) * t - 1.0
  }
}

private fun Duration.seconds(): Double = toDouble(DurationUnit.SECONDS)

private fun Double.secondsToDuration(): Duration = (this * NANOS_PER_SECOND).nanoseconds

private const val NANOS_PER_SECOND = 1_000_000_000.0
private const val SIMPSON_STEPS = 256
private const val BISECTION_STEPS = 64

package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.clipOffsetsOf
import kotlin.time.Duration

/**
 * The most passes one track may lay. A guard the planner holds every track to, not a limit any backend publishes.
 *
 * A pass is an ffmpeg split branch, an AVFoundation time range insertion, an item in a media3 sequence, or a browser
 * source node scheduled for its slot. The count is read per track, so a composition of several tracks may lay this
 * many on each of them.
 */
@InternalFilmstripApi
public const val MAX_LAID_PASSES: Int = 2_000

/**
 * One clip of a track, laid down at one place in the run.
 *
 * @property index Which entry of the lengths the schedule was derived from, so which clip of the
 *   track this plays.
 * @property offset Where this pass opens within the run, counted from the track's own start.
 * @property length How long this pass holds. Shorter than the clip's own length only on the last
 *   pass, cut where the run ends.
 */
@InternalFilmstripApi
public class LaidPass(
  public val index: Int,
  public val offset: Duration,
  public val length: Duration,
)

/**
 * How much of the composition one track covers, counted from the track's own start.
 *
 * A looping track runs from where it starts to the end of the composition, and one laid down once runs the sum of its
 * own [lengths]. This is what [passesCovering] fills, derived here so a backend, the planner and a test all read the
 * same run.
 *
 * @param duration How long the whole composition runs.
 */
@InternalFilmstripApi
public fun runLengthOf(
  looping: Boolean,
  start: Duration,
  lengths: List<Duration>,
  duration: Duration,
): Duration =
  if (looping) {
    maxOf(duration - start, Duration.ZERO)
  } else {
    lengths.fold(Duration.ZERO, Duration::plus)
  }

/**
 * The run described by [lengths] and [overlaps], counted from the track's own start.
 *
 * A looping track runs from where it starts to the end of the composition. One laid down once runs the sum of its
 * [lengths] less the sum of its [overlaps], as `overlapsOf` gives them.
 *
 * @param duration How long the whole composition runs.
 */
@InternalFilmstripApi
public fun runLengthOf(
  looping: Boolean,
  start: Duration,
  lengths: List<Duration>,
  overlaps: List<Duration>,
  duration: Duration,
): Duration =
  if (looping) {
    maxOf(duration - start, Duration.ZERO)
  } else {
    periodOf(lengths, overlaps)
  }

/**
 * The run described by [lengths] laid down enough times to cover [fill], with the last pass cut
 * where it runs past.
 *
 * One code path for both kinds of track. A track that does not loop passes the sum of its own
 * lengths and gets one uncut pass per clip in order, and a looping one passes the run it has to
 * cover. A run that adds up to nothing, or nothing to fill, lays nothing at all.
 */
@InternalFilmstripApi
public fun passesCovering(
  lengths: List<Duration>,
  fill: Duration,
): List<LaidPass> = passesCovering(lengths, lengths.map { Duration.ZERO }, fill)

/**
 * The run described by [lengths] laid down enough times to cover [fill], where each clip opens its entry of
 * [overlaps] before the one ahead of it ends.
 *
 * Clip `i` opens on pass `p` at its offset from `clipOffsetsOf` plus `p` periods, where a period is the sum of the
 * lengths less the sum of every overlap, the first included. The last pass is cut where [fill] ends and a pass keeps
 * its whole length otherwise.
 */
@InternalFilmstripApi
public fun passesCovering(
  lengths: List<Duration>,
  overlaps: List<Duration>,
  fill: Duration,
): List<LaidPass> {
  val period = periodOf(lengths, overlaps)
  if (period <= Duration.ZERO || fill <= Duration.ZERO) return emptyList()

  val offsets = clipOffsetsOf(lengths, overlaps)
  val passes = mutableListOf<LaidPass>()
  var turn = 0
  var opened = true
  while (opened) {
    opened = false
    lengths.forEachIndexed { index, length ->
      val offset = offsets[index] + period * turn
      if (offset < fill) {
        passes += LaidPass(index, offset, minOf(length, fill - offset))
        opened = true
      }
    }
    turn++
  }
  return passes
}

/**
 * How many passes [passesCovering] would lay over the same run, worked out from [lengths] rather than by laying them.
 *
 * Each clip of the run opens one pass per turn that still begins before [fill], counted from where the clip sits
 * inside the run. A count past [Int.MAX_VALUE] is reported as [Int.MAX_VALUE], which is over any ceiling a caller
 * reads it against.
 */
@InternalFilmstripApi
public fun passCountCovering(
  lengths: List<Duration>,
  fill: Duration,
): Int = passCountCovering(lengths, lengths.map { Duration.ZERO }, fill)

/**
 * How many passes [passesCovering] would lay over the same run and [overlaps], worked out rather than laid.
 *
 * Each clip opens one pass per turn that still begins before [fill], counted from its offset in the period. A count
 * past [Int.MAX_VALUE] is reported as [Int.MAX_VALUE].
 */
@InternalFilmstripApi
public fun passCountCovering(
  lengths: List<Duration>,
  overlaps: List<Duration>,
  fill: Duration,
): Int {
  val period = periodOf(lengths, overlaps)
  if (period <= Duration.ZERO || fill <= Duration.ZERO) return 0

  val periodNanos = period.inWholeNanoseconds
  val most = Int.MAX_VALUE.toLong()
  var count = 0L
  clipOffsetsOf(lengths, overlaps).forEach { offset ->
    val room = (fill - offset).inWholeNanoseconds
    if (room > 0) {
      val turns = ((room - 1) / periodNanos + 1).coerceAtMost(most)
      count = (count + turns).coerceAtMost(most)
    }
  }
  return count.toInt()
}

private fun periodOf(
  lengths: List<Duration>,
  overlaps: List<Duration>,
): Duration = lengths.fold(Duration.ZERO, Duration::plus) - overlaps.fold(Duration.ZERO, Duration::plus)

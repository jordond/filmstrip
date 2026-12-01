package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.WINDOW_CLOCK
import dev.jordond.filmstrip.internal.ratioText
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.NEAREST_FRAME_TIE
import dev.jordond.filmstrip.transform.internal.holdsNoFrame
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.sourceRateOr
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The trim and the clock this clip's picture is read off its input with at [frameRate], ahead of any effect.
 *
 * The frame nearest a slot's source time can sit outside the trim, so a retimed read opens on the frame its first slot
 * shows and runs a frame past the trim's end, and the retimed clock and the tail's cut decide what shows. A plain read
 * restarts on the first frame the trim holds, which is the frame its first slot shows. Both clocks open on that slot,
 * so [readClockOrigin] is the origin of either.
 */
internal fun ResolvedClip.readAt(frameRate: FrameRate): List<FilterNode> {
  val window = readWindow(frameRate)
  val trim =
    FilterNode(
      "trim",
      "start" to formatSeconds(window.opens.seconds()),
      "end" to formatSeconds(window.end.seconds()),
    )
  if (!retimes(frameRate)) return listOf(trim, RESTART_PTS)
  return listOf(trim) + retimedNodes(start, speed, frameRate, sourceRateOr(frameRate), spanLead(frameRate))
}

/**
 * The source time a read of a clip's picture keeps.
 *
 * @property opens The source time the read keeps frames from.
 * @property end The source time the read keeps no frame at or past.
 */
internal class ReadWindow(
  val opens: Duration,
  val end: Duration,
)

/**
 * The source time [readAt] trims this clip's picture to at [frameRate].
 *
 * A retimed read opens half a source frame ahead of the frame its first slot shows and runs a frame past the clip's
 * end. A plain read keeps the clip's own span of its source.
 */
internal fun ResolvedClip.readWindow(frameRate: FrameRate): ReadWindow =
  if (retimes(frameRate)) {
    ReadWindow(retimedReadOpens(frameRate), end + 1.seconds / sourceRateOr(frameRate))
  } else {
    ReadWindow(start, end)
  }

/**
 * Whether this clip's frames are moved onto its slots at [frameRate] by their source time.
 *
 * A source at another rate leaves `fps` to keep the frame its own rounding picks, a trim holding no frame has none to
 * restart the clock on, and a clock restarted on the first frame a trim holds shows the wrong frame when the nearest is
 * the one before it or the span opens far enough off its first slot to land a slot on the next one.
 */
internal fun ResolvedClip.retimes(frameRate: FrameRate): Boolean =
  speed != 1.0 ||
    sourceRateOr(frameRate) != frameRate.toDouble() ||
    holdsNoFrame(frameRate) ||
    !restartShowsTheNearestFrames(frameRate)

/**
 * Moves a clip's frames onto the output slots [speed] plays them at, counted from [trimStart] whichever frame the trim
 * opens on, so a slot shows the same source frame from any window.
 *
 * The clock runs in ticks a slot divides into exactly, so a window's shift is a whole number of slots and a frame
 * halfway between two slots rounds the same way from every window. `fps` then writes one frame per slot from the
 * window's opening, dropping what the seek delivered ahead of it and holding the frame showing when it opens. The slot
 * count the tail cuts to is what holds the clip's length, so nothing here decides how long it runs.
 *
 * The clip's first slot is the clock's zero, and [trimStart] plays where the span opens, [spanLead] past that slot's
 * time, so a slot reads the source time `sourceTimeOfSlot` gives it. The first slot of a clip that continues the one
 * before it sits at the clock's zero ahead of the trim start, and shows the frame nearest to the source time that
 * puts it at.
 *
 * Each frame then moves onto the nearest whole microsecond, the time base a live input is stamped on, so an effect
 * reading the time and its live form read the same one.
 *
 * `fps` keeps the last frame that rounds onto a slot, so the clock is moved until that frame is the one nearest the
 * slot's source time. That takes half a slot less half a source frame at [speed], which is negative once a source frame
 * outlasts a slot, and the frames that moves the end of the clip back by are held at its end.
 *
 * Every frame's time is read [NEAREST_FRAME_TIE] late. Where a slot's source time sits within that of half way between
 * two frames, the later one then rounds onto the next slot and the slot keeps the earlier one, the frame
 * [nearestSourceFrame] picks at a tie. That holds to this clock's tick.
 *
 * @param sourceRate The frame rate of the source being read.
 * @param spanLead How far past its first slot's time the clip's span opens, negative when it opens ahead of it.
 */
internal fun retimedNodes(
  trimStart: Duration,
  speed: Double,
  frameRate: FrameRate,
  sourceRate: Double,
  spanLead: Duration,
): List<FilterNode> {
  val nearest = (TICKS_PER_SLOT - TICKS_PER_SLOT * frameRate.toDouble() / (sourceRate * speed)) / 2
  val shift = (nearest + spanLead.seconds() * frameRate.toDouble() * TICKS_PER_SLOT).roundToLong()
  val opens = formatSeconds(trimStart.seconds())
  val tie = formatSeconds(NEAREST_FRAME_TIE.seconds())
  val clock = "trunc((PTS-$opens/TB+$tie/TB)/$speed)+($shift)-round($WINDOW_CLOCK/TB)"
  return buildList {
    add(FilterNode("settb", "expr" to "${frameRate.denominator}/${frameRate.numerator.toLong() * TICKS_PER_SLOT}"))
    add(FilterNode("setpts", "expr" to clock))
    add(FilterNode("fps", "fps" to frameRate.ratioText, "start_time" to "0"))
    if (shift < 0) add(FilterNode("tpad", "stop_mode" to "clone", "stop" to (-shift / TICKS_PER_SLOT + 1).toString()))
    add(FilterNode("settb", "expr" to "1/$LIVE_STAMP_BASE"))
  }
}

private const val TICKS_PER_SLOT = 1_000

/**
 * How far past its first slot's time this clip's span opens at [frameRate], negative when it opens ahead of it.
 */
internal fun ResolvedClip.spanLead(frameRate: FrameRate): Duration = span.start - readClockOrigin(frameRate)

/**
 * Where the clock a read of this clip hands its effects has its zero in the composition at [frameRate].
 *
 * It is the time of the first slot the clip covers, so the frame on each slot reads that slot's own time, whether the
 * clip opens on a slot or between two.
 */
internal fun ResolvedClip.readClockOrigin(frameRate: FrameRate): Duration =
  outputSlotTime(outputSlotOf(span.start, frameRate), frameRate)

/**
 * Whether a clock restarted on the first frame this clip's trim holds shows on each slot the frame [nearestSourceFrame]
 * picks for it.
 *
 * At speed 1 on a source at the output's rate each slot past the first steps one frame on, so the first two slots
 * decide it. Reads the source's frame grid from zero the way `holdsNoFrame` does, with each frame on its whole
 * microsecond, and [outputRate] stands in for a source that names no rate.
 */
internal fun ResolvedClip.restartShowsTheNearestFrames(outputRate: FrameRate): Boolean {
  val slots = outputSlotsOf(span, outputRate)
  if (slots.isEmpty()) return true
  val rate = sourceRateOr(outputRate)
  val opening = ceil(start.seconds() * rate).toLong()
  return (slots.first..minOf(slots.first + 1, slots.last)).all { slot ->
    gridFrameNearest(sourceTimeOfSlot(start, span.start, speed, slot, outputRate, runStart), rate) ==
      opening + slot - slots.first
  }
}

/**
 * Where a retimed read of this clip opens, half a source frame ahead of the frame its first slot shows, so no frame
 * before that one reaches the clock.
 *
 * Reads the source's frame grid the way [restartShowsTheNearestFrames] does.
 */
internal fun ResolvedClip.retimedReadOpens(outputRate: FrameRate): Duration {
  val rate = sourceRateOr(outputRate)
  val first = outputSlotOf(span.start, outputRate)
  val shown = gridFrameNearest(sourceTimeOfSlot(start, span.start, speed, first, outputRate, runStart), rate)
  return (gridFrameTime(shown, rate) - 1.seconds / rate / 2).coerceAtLeast(Duration.ZERO)
}

private fun gridFrameNearest(
  target: Duration,
  rate: Double,
): Long {
  val index = floor(target.inWholeMicroseconds * rate / MICROS_PER_SECOND).toLong()
  val frames = listOf(index, index + 1).map { gridFrameTime(it, rate) }
  return index + checkNotNull(nearestSourceFrame(frames, target))
}

private fun gridFrameTime(
  index: Long,
  rate: Double,
): Duration = (index * MICROS_PER_SECOND / rate).toLong().microseconds

private const val MICROS_PER_SECOND = 1_000_000.0

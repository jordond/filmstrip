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

internal fun ResolvedClip.readAt(frameRate: FrameRate): List<FilterNode> {
  val window = readWindow(frameRate)
  val trim =
    FilterNode(
      "trim",
      "start" to formatSeconds(window.opens.seconds()),
      "end" to formatSeconds(window.end.seconds()),
    )
  if (!retimes(frameRate)) return listOf(trim, RESTART_PTS)
  return listOf(trim) + retimedNodes(start, steadyFactor, frameRate, sourceRateOr(frameRate), spanLead(frameRate))
}

internal class ReadWindow(
  val opens: Duration,
  val end: Duration,
)

internal fun ResolvedClip.readWindow(frameRate: FrameRate): ReadWindow =
  if (retimes(frameRate)) {
    ReadWindow(retimedReadOpens(frameRate), end + 1.seconds / sourceRateOr(frameRate))
  } else {
    ReadWindow(start, end)
  }

internal fun ResolvedClip.retimes(frameRate: FrameRate): Boolean =
  speed.constantFactor != 1.0 ||
    sourceRateOr(frameRate) != frameRate.toDouble() ||
    holdsNoFrame(frameRate) ||
    !restartShowsTheNearestFrames(frameRate)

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

internal val ResolvedClip.steadyFactor: Double
  get() = checkNotNull(speed.constantFactor) { "ffmpeg lays one factor a clip." }

internal fun ResolvedClip.spanLead(frameRate: FrameRate): Duration = span.start - readClockOrigin(frameRate)

internal fun ResolvedClip.readClockOrigin(frameRate: FrameRate): Duration =
  outputSlotTime(outputSlotOf(span.start, frameRate), frameRate)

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

package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.avfoundation.internal.interop.SampleTimes
import dev.jordond.filmstrip.avfoundation.internal.interop.sampleTimesAround
import dev.jordond.filmstrip.avfoundation.internal.interop.tickTime
import dev.jordond.filmstrip.avfoundation.internal.time.MEDIA_TIMESCALE
import dev.jordond.filmstrip.avfoundation.internal.time.ticks
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.edit.sourceLengthOf
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.transform.internal.SHUTTER_REACH
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.shutterReference
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMutableCompositionTrack
import platform.CoreMedia.CMTimeRangeMake
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
internal suspend fun AVMutableCompositionTrack.insertShown(
  source: AVAssetTrack,
  clip: ResolvedClip,
  slots: LongRange,
  grid: FrameRate,
  references: AVMutableCompositionTrack? = null,
  samplesOf: suspend (
    from: Duration,
    to: Duration,
  ) -> SampleTimes? = { from, to -> source.sampleTimesAround(from, to) },
): ShutterTimes? {
  val covered = outputSlotsOf(clip.span, grid)
  val targets =
    covered.map {
      sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, it, grid, clip.runStart)
    }
  val samples =
    samplesOf(if (references == null) targets.first() else targets.first() - SHUTTER_REACH, targets.last())
      ?: throw AvLoweringFailure(FilmstripError.SourceUnreadable(clip.source.describe(), unreadTimes(clip)))
  val count = (slots.last - slots.first + 1).toInt()
  val shown =
    IntArray(count) {
      samples.shownOf(checkNotNull(nearestSourceFrame(samples.times, targets[minOf(it, targets.lastIndex)])))
    }
  val speeds = DoubleArray(count) { factorOfSlot(clip, slots.first + it, grid) }
  val slotTicks = LongArray(count + 1) { outputSlotTime(slots.first + it, grid).ticks() }
  insertRow(source, clip, ShownRow(samples, speeds, shown, slotTicks, slots.first, grid))
  if (references == null) return null

  val before = shown.map { frame -> shutterReference(samples.times, frame, clip.start)?.let(samples::shownOf) }
  val held = IntArray(count) { before[it] ?: shown[it] }
  references.insertRow(source, clip, ShownRow(samples, speeds, held, slotTicks, slots.first, grid))
  return ShutterTimes(
    slotTicks = slotTicks.copyOf(count),
    shown = shown.map { samples.times[it] },
    references = before.map { frame -> frame?.let { samples.times[it] } },
  )
}

@OptIn(ExperimentalForeignApi::class)
private fun AVMutableCompositionTrack.insertRow(
  source: AVAssetTrack,
  clip: ResolvedClip,
  row: ShownRow,
) {
  val shown = row.shown
  val count = shown.size
  var index = 0
  while (index < count) {
    val opens = row.slotTicks[index]
    var held = index + 1
    while (held < count && shown[held] == shown[index]) held++
    val played = row.playedFrom(index)?.takeIf { it.closes > held }
    val closes = played?.closes ?: held
    val length = row.slotTicks[closes] - opens
    val inserted =
      if (played != null) {
        insertPlayed(source, opens, length, played)
      } else {
        insertHeld(source, opens, length, row.samples.heldTickOf(shown[index]))
      }
    if (!inserted) {
      val laid = opens - row.slotTicks[0]
      if (laid > 0) removeTimeRange(CMTimeRangeMake(start = tickTime(row.slotTicks[0]), duration = tickTime(laid)))
      throw AvLoweringFailure(FilmstripError.Underlying(null, refusedSegment(clip, opens)))
    }
    index = closes
  }
}

private fun factorOfSlot(
  clip: ResolvedClip,
  slot: Long,
  grid: FrameRate,
): Double {
  val offset = outputSlotTime(slot, grid) - clip.span.start
  val steps = clip.speed.steps
  return (steps.lastOrNull { it.outputFrom <= offset } ?: steps.first()).factor
}

private fun unreadTimes(clip: ResolvedClip): String =
  "AVFoundation could not read the frame times of ${clip.source.describe()}, so no output frame can be given the " +
    "source frame nearest it."

private fun refusedSegment(
  clip: ResolvedClip,
  opens: Long,
): String {
  val at = (opens.toDouble() / MEDIA_TIMESCALE).seconds
  return "AVFoundation refused to lay ${clip.source.describe()} on the video track at $at."
}

private class PlayedRow(
  val closes: Int,
  val read: Long,
  val sourceTicks: Long,
)

private class ShownRow(
  val samples: SampleTimes,
  val speeds: DoubleArray,
  val shown: IntArray,
  val slotTicks: LongArray,
  private val firstSlot: Long,
  private val grid: FrameRate,
) {
  private val lowest = DoubleArray(shown.size)
  private val highest = DoubleArray(shown.size)

  fun playedFrom(index: Int): PlayedRow? {
    val opens = slotTicks[index]
    val speed = speeds[index]
    var low = 0.0
    var high = Double.MAX_VALUE
    var closes = index
    while (closes < shown.size && speeds[closes] == speed) {
      val frame = shown[closes]
      val nextLow = maxOf(low, samples.readTickOf(frame) - speed * earliestOf(closes, opens))
      val nextHigh =
        minOf(
          high,
          samples.lastTickOf(frame) - speed * latestOf(closes, opens),
          (samples.endTick - sourceTicksOf(slotTicks[closes + 1] - opens, speed)).toDouble(),
        )
      if (ceil(nextLow) > floor(nextHigh)) break
      low = nextLow
      high = nextHigh
      lowest[closes] = low
      highest[closes] = high
      closes++
    }
    if (closes == index) return null
    rowUntil(index, closes)?.let { return it }
    var failing = closes
    var found: PlayedRow? = null
    var holding = index
    while (failing - holding > 1) {
      val middle = (holding + failing) / 2
      val row = rowUntil(index, middle)
      if (row != null) {
        found = row
        holding = middle
      } else {
        failing = middle
      }
    }
    return found
  }

  private fun rowUntil(
    index: Int,
    closes: Int,
  ): PlayedRow? {
    val first = ceil(lowest[closes - 1]).toLong()
    val last = floor(highest[closes - 1]).toLong()
    val own = samples.readTickOf(shown[index])
    val read = if (own in first..last) own else (first + last) / 2
    val sourceTicks = sourceTicksOf(slotTicks[closes] - slotTicks[index], speeds[index])
    return if (holds(index, closes, read, sourceTicks)) PlayedRow(closes, read, sourceTicks) else null
  }

  private fun holds(
    index: Int,
    closes: Int,
    read: Long,
    sourceTicks: Long,
  ): Boolean {
    val opens = slotTicks[index]
    val length = slotTicks[closes] - opens
    if (read < 0 || read + sourceTicks > samples.endTick) return false
    return (index until closes).all { slot ->
      val frame = shown[slot]
      read * length + earliestOf(slot, opens) * sourceTicks >= samples.readTickOf(frame) * length &&
        read * length + latestOf(slot, opens) * sourceTicks <= samples.lastTickOf(frame) * length
    }
  }

  private fun sourceTicksOf(
    length: Long,
    speed: Double,
  ): Long = sourceLengthOf((length.toDouble() / MEDIA_TIMESCALE).seconds, speed).ticks()

  private fun earliestOf(
    slot: Int,
    opens: Long,
  ): Long = (slotTicks(slot) / grid.numerator - opens).coerceAtLeast(0)

  private fun latestOf(
    slot: Int,
    opens: Long,
  ): Long = (slotTicks(slot) + grid.numerator - 1) / grid.numerator - opens

  private fun slotTicks(slot: Int): Long = (firstSlot + slot) * MEDIA_TIMESCALE * grid.denominator
}

@OptIn(ExperimentalForeignApi::class)
private fun AVMutableCompositionTrack.insertPlayed(
  source: AVAssetTrack,
  opens: Long,
  length: Long,
  row: PlayedRow,
): Boolean {
  val inserted =
    insertTimeRange(
      timeRange = CMTimeRangeMake(start = tickTime(row.read), duration = tickTime(row.sourceTicks)),
      ofTrack = source,
      atTime = tickTime(opens),
      error = null,
    )
  if (inserted && row.sourceTicks != length) {
    scaleTimeRange(CMTimeRangeMake(start = tickTime(opens), duration = tickTime(row.sourceTicks)), tickTime(length))
  }
  return inserted
}

@OptIn(ExperimentalForeignApi::class)
private fun AVMutableCompositionTrack.insertHeld(
  source: AVAssetTrack,
  opens: Long,
  length: Long,
  read: Long,
): Boolean {
  val inserted =
    insertTimeRange(
      timeRange = CMTimeRangeMake(start = tickTime(read), duration = tickTime(1)),
      ofTrack = source,
      atTime = tickTime(opens),
      error = null,
    )
  if (inserted) scaleTimeRange(CMTimeRangeMake(start = tickTime(opens), duration = tickTime(1)), tickTime(length))
  return inserted
}

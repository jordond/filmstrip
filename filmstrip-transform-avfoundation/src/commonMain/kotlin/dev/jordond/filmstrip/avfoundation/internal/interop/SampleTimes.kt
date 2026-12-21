package dev.jordond.filmstrip.avfoundation.internal.interop

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.avfoundation.internal.time.MEDIA_TIMESCALE
import dev.jordond.filmstrip.avfoundation.internal.time.NANOS_TIMESCALE
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVSampleCursor
import platform.AVFoundation.asset
import platform.AVFoundation.canProvideSampleCursors
import platform.AVFoundation.duration
import platform.AVFoundation.makeSampleCursorWithPresentationTimeStamp
import platform.AVFoundation.presentationTimeStamp
import platform.AVFoundation.timeRange
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeAdd
import platform.CoreMedia.CMTimeConvertScale
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMTimeRangeGetEnd
import platform.CoreMedia.CMTimeSubtract
import platform.CoreMedia.kCMTimeFlags_Indefinite
import platform.CoreMedia.kCMTimeFlags_NegativeInfinity
import platform.CoreMedia.kCMTimeFlags_PositiveInfinity
import platform.CoreMedia.kCMTimeFlags_Valid
import platform.CoreMedia.kCMTimeRoundingMethod_RoundTowardNegativeInfinity
import platform.CoreMedia.kCMTimeRoundingMethod_RoundTowardPositiveInfinity
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

internal class SampleTimes(
  val times: List<Duration>,
  private val readTicks: LongArray,
  val endTick: Long,
  private val reachesEnd: Boolean,
) {
  fun readTickOf(index: Int): Long = readTicks[index]

  fun lastTickOf(index: Int): Long =
    when {
      index < readTicks.lastIndex -> readTicks[index + 1] - 1
      reachesEnd -> endTick - 1
      else -> readTicks[index]
    }

  fun shownOf(index: Int): Int {
    var shown = index
    while (shown < readTicks.lastIndex && readTicks[shown + 1] == readTicks[index]) shown++
    return shown
  }

  fun heldTickOf(index: Int): Long = minOf(readTicks[index], endTick - 1)
}

@OptIn(ExperimentalForeignApi::class)
internal suspend fun AVAssetTrack.sampleTimesAround(
  from: Duration,
  to: Duration,
  cap: Int = SAMPLE_TIMES_CAP,
): SampleTimes? {
  val trackEnd = mediaEnd()
  val end = trackEnd.toDuration()
  val endTick =
    CMTimeConvertScale(trackEnd, MEDIA_TIMESCALE, kCMTimeRoundingMethod_RoundTowardNegativeInfinity)
      .useContents { value }
  var margin = 1.seconds
  while (true) {
    val opens = (from - margin).coerceAtLeast(Duration.ZERO)
    val closes = minOf(to + margin, end)
    val composed = composedTimesWithin(opens, closes, cap) ?: return null
    val reachesBack = opens == Duration.ZERO || composed.nanos[0] <= from.inWholeNanoseconds
    val reachesOn = closes >= end || composed.nanos[composed.size - 1] >= to.inWholeNanoseconds
    if (reachesBack && reachesOn) {
      return SampleTimes(
        times = List(composed.size) { composed.nanos[it].nanoseconds },
        readTicks = composed.ticks.copyOf(composed.size),
        endTick = endTick,
        reachesEnd = closes >= end,
      )
    }
    margin *= 2
  }
}

private class ComposedTimes(
  val nanos: LongArray,
  val ticks: LongArray,
  val size: Int,
)

@OptIn(ExperimentalForeignApi::class)
private suspend fun AVAssetTrack.composedTimesWithin(
  opens: Duration,
  closes: Duration,
  cap: Int,
): ComposedTimes? {
  if (!canProvideSampleCursors) return null
  val shift = editShiftTime()
  val shifted = shift.useContents { value != 0L }
  val opening = CMTimeMake(value = opens.inWholeNanoseconds, timescale = NANOS_TIMESCALE)
  val cursor = makeSampleCursorWithPresentationTimeStamp(CMTimeSubtract(opening, shift)) ?: return null
  val opensNanos = opens.inWholeNanoseconds
  val closesNanos = closes.inWholeNanoseconds

  val context = currentCoroutineContext()
  var nanos = LongArray(INITIAL_SAMPLES)
  var ticks = LongArray(INITIAL_SAMPLES)
  var count = 0
  while (cursor.composedNanos(shift, shifted) > opensNanos && cursor.stepInPresentationOrderByCount(-1) != 0L) {
    context.ensureActive()
  }
  var reading = true
  while (reading) {
    context.ensureActive()
    if (count > cap) throw AvLoweringFailure(FilmstripError.Underlying(null, pastCap(cap)))
    if (count == nanos.size) {
      val grown = minOf(count * 2L, cap + 1L).toInt()
      nanos = nanos.copyOf(grown)
      ticks = ticks.copyOf(grown)
    }
    val presented = cursor.presentationTimeStamp
    (if (shifted) CMTimeAdd(presented, shift) else presented).useContents {
      if ((flags and NUMERIC_FLAGS) == kCMTimeFlags_Valid) {
        nanos[count] = (value.toDouble() / timescale).coerceAtLeast(0.0).seconds.inWholeNanoseconds
        ticks[count] = ticksAtOrAfter(value, timescale).coerceAtLeast(0)
      } else {
        val time = readValue()
        nanos[count] = time.toDuration().inWholeNanoseconds
        ticks[count] = time.readTick()
      }
    }
    reading = nanos[count] < closesNanos && cursor.stepInPresentationOrderByCount(1) != 0L
    count++
  }

  nanos.sort(0, count)
  ticks.sort(0, count)
  var distinct = 0
  for (index in 0 until count) {
    if (distinct == 0 || nanos[index] != nanos[distinct - 1]) {
      nanos[distinct] = nanos[index]
      ticks[distinct] = ticks[index]
      distinct++
    }
  }
  return ComposedTimes(nanos, ticks, distinct)
}

@OptIn(ExperimentalForeignApi::class)
private fun AVSampleCursor.composedNanos(
  shift: CValue<CMTime>,
  shifted: Boolean,
): Long =
  (if (shifted) CMTimeAdd(presentationTimeStamp, shift) else presentationTimeStamp).toDuration().inWholeNanoseconds

@OptIn(ExperimentalForeignApi::class)
internal fun AVAssetTrack.mediaEnd(): CValue<CMTime> {
  val own = CMTimeRangeGetEnd(timeRange)
  val valid = own.useContents { (flags and kCMTimeFlags_Valid) != 0u }
  return if (valid) own else asset?.duration ?: own
}

@OptIn(ExperimentalForeignApi::class)
private fun CValue<CMTime>.readTick(): Long =
  CMTimeConvertScale(this, MEDIA_TIMESCALE, kCMTimeRoundingMethod_RoundTowardPositiveInfinity)
    .useContents { value }
    .coerceAtLeast(0)

@OptIn(ExperimentalForeignApi::class)
internal fun tickTime(tick: Long): CValue<CMTime> = CMTimeMake(value = tick, timescale = MEDIA_TIMESCALE)

private const val INITIAL_SAMPLES = 1_024

internal const val SAMPLE_TIMES_CAP: Int = 10_000_000

internal fun pastCap(cap: Int): String =
  "A clip reads the times of more than $cap frames of one video track, which is more than this backend lays for one " +
    "clip."

private val NUMERIC_FLAGS =
  kCMTimeFlags_Valid or kCMTimeFlags_PositiveInfinity or kCMTimeFlags_NegativeInfinity or kCMTimeFlags_Indefinite

private fun ticksAtOrAfter(
  value: Long,
  timescale: Int,
): Long {
  val whole = value.floorDiv(timescale.toLong())
  val part = (value - whole * timescale) * MEDIA_TIMESCALE
  return whole * MEDIA_TIMESCALE + (part + timescale - 1) / timescale
}

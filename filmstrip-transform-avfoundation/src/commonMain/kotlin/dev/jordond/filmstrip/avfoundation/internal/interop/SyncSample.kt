package dev.jordond.filmstrip.avfoundation.internal.interop

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.avfoundation.internal.time.NANOS_TIMESCALE
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAssetTrackSegment
import platform.AVFoundation.AVSampleCursor
import platform.AVFoundation.canProvideSampleCursors
import platform.AVFoundation.currentSampleSyncInfo
import platform.AVFoundation.makeSampleCursorWithPresentationTimeStamp
import platform.AVFoundation.presentationTimeStamp
import platform.AVFoundation.segments
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMTimeSubtract
import platform.CoreMedia.kCMTimeZero
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration

@OptIn(ExperimentalForeignApi::class)
internal suspend fun AVAssetTrack.syncSampleAtOrBefore(
  time: Duration,
  cap: Int = SAMPLE_TIMES_CAP,
  floor: Duration = Duration.ZERO,
): Duration? {
  val walk = walkAtOrBefore(time, cap) ?: return null
  while (true) {
    val at = walk.at()
    if (at <= time && walk.isFullSync()) return at.takeIf { it >= floor }
    if (at < floor || !walk.step(-1)) return null
  }
}

@OptIn(ExperimentalForeignApi::class)
internal suspend fun AVAssetTrack.syncSampleAfter(
  time: Duration,
  ceiling: Duration,
  cap: Int = SAMPLE_TIMES_CAP,
): Duration? {
  val walk = walkAtOrBefore(time, cap) ?: return null
  while (walk.step(1)) {
    val at = walk.at()
    if (at > ceiling) return null
    if (at > time && walk.isFullSync()) return at
  }
  return null
}

@OptIn(ExperimentalForeignApi::class)
private suspend fun AVAssetTrack.walkAtOrBefore(
  time: Duration,
  cap: Int,
): SampleWalk? {
  if (!canProvideSampleCursors) return null
  val shift = editShift()
  val target = CMTimeMake(value = time.inWholeNanoseconds, timescale = NANOS_TIMESCALE)
  val cursor = makeSampleCursorWithPresentationTimeStamp(CMTimeSubtract(target, editShiftTime())) ?: return null
  val walk = SampleWalk(cursor, shift, cap, currentCoroutineContext())
  while (walk.at() > time) {
    if (!walk.step(-1)) break
  }
  while (walk.step(1)) {
    if (walk.at() > time) {
      cursor.stepInPresentationOrderByCount(-1)
      break
    }
  }
  return walk
}

@OptIn(ExperimentalForeignApi::class)
private class SampleWalk(
  private val cursor: AVSampleCursor,
  private val shift: Duration,
  private val cap: Int,
  private val context: CoroutineContext,
) {
  private var steps = 0

  fun at(): Duration = cursor.composedAt(shift)

  fun isFullSync(): Boolean = cursor.isFullSync()

  fun step(by: Long): Boolean {
    context.ensureActive()
    if (++steps > cap) throw AvLoweringFailure(FilmstripError.Underlying(null, pastCap(cap)))
    return cursor.stepInPresentationOrderByCount(by) == by
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun AVSampleCursor.composedAt(shift: Duration): Duration =
  (presentationTimeStamp.toDuration() + shift).coerceAtLeast(Duration.ZERO)

@OptIn(ExperimentalForeignApi::class)
internal fun AVSampleCursor.isFullSync(): Boolean = currentSampleSyncInfo.useContents { sampleIsFullSync }

@OptIn(ExperimentalForeignApi::class)
internal fun AVAssetTrack.editShift(): Duration =
  firstEdit()?.timeMapping?.useContents {
    target.start.readValue().toDuration() - source.start.readValue().toDuration()
  } ?: Duration.ZERO

@OptIn(ExperimentalForeignApi::class)
internal fun AVAssetTrack.editShiftTime(): CValue<CMTime> =
  firstEdit()?.timeMapping?.useContents { CMTimeSubtract(target.start.readValue(), source.start.readValue()) }
    ?: kCMTimeZero.readValue()

private fun AVAssetTrack.firstEdit(): AVAssetTrackSegment? =
  segments.filterIsInstance<AVAssetTrackSegment>().firstOrNull { !it.empty }

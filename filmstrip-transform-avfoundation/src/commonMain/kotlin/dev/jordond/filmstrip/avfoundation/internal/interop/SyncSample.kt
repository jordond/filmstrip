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
import kotlin.time.Duration

@OptIn(ExperimentalForeignApi::class)
internal suspend fun AVAssetTrack.syncSampleAtOrBefore(
  time: Duration,
  cap: Int = SAMPLE_TIMES_CAP,
): Duration? {
  if (!canProvideSampleCursors) return null
  val shift = editShift()
  val target = CMTimeMake(value = time.inWholeNanoseconds, timescale = NANOS_TIMESCALE)
  val cursor = makeSampleCursorWithPresentationTimeStamp(CMTimeSubtract(target, editShiftTime())) ?: return null
  val context = currentCoroutineContext()
  var steps = 0

  fun step(by: Long): Boolean {
    context.ensureActive()
    if (++steps > cap) throw AvLoweringFailure(FilmstripError.Underlying(null, pastCap(cap)))
    return cursor.stepInPresentationOrderByCount(by) == by
  }

  while (cursor.composedAt(shift) > time) {
    if (!step(-1)) break
  }
  while (step(1)) {
    if (cursor.composedAt(shift) > time) {
      cursor.stepInPresentationOrderByCount(-1)
      break
    }
  }
  while (true) {
    val at = cursor.composedAt(shift)
    if (at <= time && cursor.isFullSync()) return at
    if (!step(-1)) return null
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

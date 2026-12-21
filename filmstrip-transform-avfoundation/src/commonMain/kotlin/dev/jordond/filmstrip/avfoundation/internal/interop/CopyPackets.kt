package dev.jordond.filmstrip.avfoundation.internal.interop

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.avfoundation.internal.time.NANOS_TIMESCALE
import dev.jordond.filmstrip.transform.internal.copy.COPY_PACKET_MARGIN
import dev.jordond.filmstrip.transform.internal.copy.CopyPacket
import dev.jordond.filmstrip.transform.internal.copy.MAX_COPY_PACKET_RATE
import dev.jordond.filmstrip.transform.internal.copy.copyPacketCap
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.canProvideSampleCursors
import platform.AVFoundation.makeSampleCursorWithPresentationTimeStamp
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMTimeSubtract
import kotlin.time.Duration

@OptIn(ExperimentalForeignApi::class)
internal suspend fun AVAssetTrack.copyPacketsWithin(
  from: Duration,
  to: Duration,
  cap: Int = copyPacketCap(from, to),
): List<CopyPacket>? {
  if (!canProvideSampleCursors) return null
  val opening = syncSampleAtOrBefore(from) ?: return null
  val shift = editShift()
  val target = CMTimeMake(value = opening.inWholeNanoseconds, timescale = NANOS_TIMESCALE)
  val cursor = makeSampleCursorWithPresentationTimeStamp(CMTimeSubtract(target, editShiftTime())) ?: return null
  val closes = to + COPY_PACKET_MARGIN
  val context = currentCoroutineContext()

  while (cursor.composedAt(shift) > opening && cursor.stepInPresentationOrderByCount(-1) == -1L) {
    context.ensureActive()
  }
  while (cursor.composedAt(shift) < opening && cursor.stepInPresentationOrderByCount(1) == 1L) {
    context.ensureActive()
  }

  return buildList {
    while (true) {
      context.ensureActive()
      if (size >= cap) throw AvLoweringFailure(FilmstripError.Underlying(null, pastCopyCap(cap, to)))
      val at = cursor.composedAt(shift)
      add(CopyPacket(at, cursor.isFullSync()))
      if (at >= closes || cursor.stepInDecodeOrderByCount(1) != 1L) break
    }
  }
}

private fun pastCopyCap(
  cap: Int,
  to: Duration,
): String =
  "A copy lists more than $cap video samples up to ${to + COPY_PACKET_MARGIN}, past the $MAX_COPY_PACKET_RATE fps a " +
    "copy reads its samples at."

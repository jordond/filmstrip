package dev.jordond.filmstrip.media3.internal

import android.media.MediaFormat
import androidx.media3.inspector.MediaExtractorCompat
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.media3.internal.bounds.LoneTrack
import dev.jordond.filmstrip.media3.internal.bounds.readExtractor
import dev.jordond.filmstrip.media3.internal.bounds.videoTrackIndex
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal suspend fun ResolvedComposition.copiedVideoEnd(): Duration? {
  if (path != ExportPath.Copy) return null
  val track = tracks.lastOrNull { it.content != TrackContent.Audio } ?: return null
  val last = track.clips.lastOrNull() ?: return null
  val sourceEnd = videoTrackEndOf(last.source, last.end) ?: return null
  if (last.end < sourceEnd || sourceEnd <= last.start) return null

  return last.span.start + (sourceEnd - last.start)
}

private suspend fun videoTrackEndOf(
  source: MediaSource,
  copyEnd: Duration,
): Duration? {
  if (source.heldFor != null) return null

  return source.readExtractor(LoneTrack.Video) {
    val track = videoTrackIndex() ?: return@readExtractor null
    val format = getTrackFormat(track)
    val declared = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
    if (declared > copyEnd.inWholeMicroseconds) return@readExtractor null
    selectTrack(track)

    var times = sampleTimesFrom(Long.MAX_VALUE)
    val opensOn = times.minOrNull() ?: return@readExtractor null
    if (times.size < 2 && opensOn > 0) times = sampleTimesFrom(opensOn - 1)
    trackEndOf(declared, times)?.microseconds
  }
}

private suspend fun MediaExtractorCompat.sampleTimesFrom(time: Long): List<Long> {
  seekTo(time, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
  val times = mutableListOf<Long>()
  while (sampleTime >= 0) {
    currentCoroutineContext().ensureActive()
    times += sampleTime
    if (!advance()) break
  }
  return times
}

internal fun trackEndOf(
  declared: Long,
  times: List<Long>,
): Long? {
  val shown = times.sortedDescending()
  val last = shown.firstOrNull() ?: return declared.takeIf { it > 0 }
  val sampled = shown.getOrNull(1)?.let { last + (last - it) } ?: last
  return maxOf(declared, sampled).takeIf { it > 0 }
}

package dev.jordond.filmstrip.media3.internal.bounds

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.inspector.MediaExtractorCompat
import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.color.EBU_PRIMARIES
import dev.jordond.filmstrip.color.SMPTE_C_PRIMARIES
import dev.jordond.filmstrip.internal.AndroidScratch
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.internal.DurationList
import dev.jordond.filmstrip.media3.internal.LongArrayBuilder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal suspend fun frameBoundsOf(
  source: MediaSource,
  start: Duration,
  end: Duration,
): WindowRead? =
  source.readExtractor(LoneTrack.Video) {
    val track = videoTrackIndex() ?: return@readExtractor WindowRead(null)
    val trackEnd = getTrackFormat(track).durationUs()
    selectTrack(track)

    val cut = end.inWholeMicroseconds
    seekTo(start.inWholeMicroseconds, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
    val read = LongArrayBuilder()
    val stoppedOn =
      walkUntilSecondSyncFrom(cut) {
        currentCoroutineContext().ensureActive()
        read.add(it)
      }
    val samples = read.build().sortDistinctInPlace()
    val last = samples.lastOrNull() ?: return@readExtractor WindowRead(null)
    val interval = samples.getOrNull(samples.lastIndex - 1)?.let { last - it }
    val shownUntil =
      listOfNotNull(stoppedOn, trackEnd, interval?.let { last + it }).firstOrNull { it > last }
        ?: return@readExtractor WindowRead(null)
    WindowRead(FrameBounds(DurationList(samples), shownUntil.microseconds))
  }

internal class WindowRead(
  val bounds: FrameBounds?,
)

internal suspend fun audioPrerollStartOf(
  source: MediaSource,
  start: Duration,
  audioOrdinal: Int,
): AudioPreroll? =
  source.readExtractor(LoneTrack.Audio) {
    val track = audioTrackIndex(audioOrdinal) ?: return@readExtractor null
    val delay = getTrackFormat(track).encoderDelay()
    selectTrack(track)
    val target = (start + delay).inWholeMicroseconds
    seekTo(target, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
    if (sampleTrackIndex != track) return@readExtractor null
    seekTo(maxOf(sampleTime - 1, 0L), MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
    val units = ArrayDeque<Long>(2)
    while (sampleTrackIndex == track && sampleTime <= target) {
      currentCoroutineContext().ensureActive()
      if (units.size == 2) units.removeFirst()
      units.addLast(sampleTime)
      if (!advance()) break
    }
    prerollUnitOf(units, target)?.let { AudioPreroll(maxOf(it, 0L).microseconds, delay) }
  }

internal fun prerollUnitOf(
  units: List<Long>,
  start: Long,
): Long? {
  val holding = units.indexOfLast { it <= start }
  return if (holding < 0) null else units[maxOf(holding - 1, 0)]
}

internal suspend fun sdPrimariesNamedBy(source: MediaSource): Int? =
  source.readPlatformExtractor {
    val track = videoTrackIndex() ?: return@readPlatformExtractor null
    val format = getTrackFormat(track)
    if (!format.containsKey(MediaFormat.KEY_COLOR_STANDARD)) return@readPlatformExtractor null
    when (format.getInteger(MediaFormat.KEY_COLOR_STANDARD)) {
      MediaFormat.COLOR_STANDARD_BT601_NTSC -> SMPTE_C_PRIMARIES
      MediaFormat.COLOR_STANDARD_BT601_PAL -> EBU_PRIMARIES
      else -> null
    }
  }

private inline fun MediaExtractorCompat.walkUntilSecondSyncFrom(
  time: Long,
  visit: (Long) -> Unit,
): Long? {
  var syncs = 0
  while (sampleTime >= 0) {
    val sample = sampleTime
    if (sample >= time && (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0 && ++syncs == 2) return sample
    visit(sample)
    if (!advance()) return null
  }
  return null
}

internal fun LongArray.sortDistinctInPlace(): LongArray {
  if (isEmpty()) return this
  sort()
  var kept = 1
  for (index in 1..lastIndex) {
    if (this[index] != this[kept - 1]) this[kept++] = this[index]
  }
  return copyOf(kept)
}

private fun MediaFormat.durationUs(): Long? =
  takeIf { it.containsKey(MediaFormat.KEY_DURATION) }?.getLong(MediaFormat.KEY_DURATION)

internal fun MediaExtractor.open(source: MediaSource): Boolean {
  when (val arm = source) {
    is MediaSource.Path -> {
      setDataSource(arm.path)
    }
    is MediaSource.Uri -> {
      setDataSource(FilmstripContext.get() ?: return false, Uri.parse(arm.uri), null)
    }
    is MediaSource.Bytes -> {
      setDataSource(AndroidScratch.fileFor(FilmstripContext.get() ?: return false, arm).path)
    }
    is MediaSource.Image, is MediaSource.Solid -> {
      return false
    }
  }
  return true
}

internal fun MediaExtractorCompat.open(source: MediaSource): Boolean {
  when (val arm = source) {
    is MediaSource.Path -> {
      setDataSource(Uri.fromFile(File(arm.path)), 0L)
    }
    is MediaSource.Uri -> {
      setDataSource(FilmstripContext.get() ?: return false, Uri.parse(arm.uri), null)
    }
    is MediaSource.Bytes -> {
      setDataSource(Uri.fromFile(AndroidScratch.fileFor(FilmstripContext.get() ?: return false, arm)), 0L)
    }
    is MediaSource.Image, is MediaSource.Solid -> {
      return false
    }
  }
  return true
}

private fun MediaFormat.encoderDelay(): Duration {
  val frames = if (containsKey(MediaFormat.KEY_ENCODER_DELAY)) getInteger(MediaFormat.KEY_ENCODER_DELAY) else 0
  val rate = if (containsKey(MediaFormat.KEY_SAMPLE_RATE)) getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0
  if (frames <= 0 || rate <= 0) return Duration.ZERO
  return ((frames * MICROS_PER_SECOND + rate - 1) / rate).microseconds
}

private const val MICROS_PER_SECOND = 1_000_000L

private fun MediaExtractorCompat.audioTrackIndex(ordinal: Int): Int? =
  trackIndexOf((0 until trackCount).map { getTrackFormat(it) }, C.TRACK_TYPE_AUDIO, ordinal)

internal fun MediaExtractorCompat.videoTrackIndex(): Int? =
  firstVideoTrackOf((0 until trackCount).map { getTrackFormat(it) })

private fun MediaExtractor.videoTrackIndex(): Int? = firstVideoTrackOf((0 until trackCount).map { getTrackFormat(it) })

private fun firstVideoTrackOf(formats: List<MediaFormat>): Int? = trackIndexOf(formats, C.TRACK_TYPE_VIDEO, 0)

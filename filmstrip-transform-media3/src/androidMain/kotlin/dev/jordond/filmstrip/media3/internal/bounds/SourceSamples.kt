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
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal suspend fun frameBoundsOf(
  source: MediaSource,
  start: Duration,
  end: Duration,
): FrameBounds? =
  withContext(Dispatchers.IO) {
    val extractor = MediaExtractorCompat()
    try {
      if (!extractor.open(source)) return@withContext null
      val track = extractor.videoTrackIndex() ?: return@withContext null
      val trackEnd = extractor.getTrackFormat(track).durationUs()
      extractor.selectTrack(track)

      val cut = end.inWholeMicroseconds
      extractor.seekTo(start.inWholeMicroseconds, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
      val read = mutableListOf<Long>()
      val stoppedOn =
        extractor.walkUntilSecondSyncFrom(cut) {
          ensureActive()
          read += it
        }
      val samples = read.distinct().sorted()
      val last = samples.lastOrNull() ?: return@withContext null
      val interval = samples.getOrNull(samples.lastIndex - 1)?.let { last - it }
      val shownUntil =
        listOfNotNull(stoppedOn, trackEnd, interval?.let { last + it }).firstOrNull { it > last }
          ?: return@withContext null
      FrameBounds(samples.map { it.microseconds }, shownUntil.microseconds)
    } catch (unwritable: MediaBytesFileFailure) {
      null
    } catch (unreadable: IOException) {
      null
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (unopened: RuntimeException) {
      null
    } finally {
      extractor.release()
    }
  }

internal suspend fun audioPrerollStartOf(
  source: MediaSource,
  start: Duration,
  audioOrdinal: Int,
): AudioPreroll? =
  withContext(Dispatchers.IO) {
    val extractor = MediaExtractorCompat()
    try {
      if (!extractor.open(source)) return@withContext null
      val track = extractor.audioTrackIndex(audioOrdinal) ?: return@withContext null
      val delay = extractor.getTrackFormat(track).encoderDelay()
      extractor.selectTrack(track)
      val target = (start + delay).inWholeMicroseconds
      extractor.seekTo(target, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
      if (extractor.sampleTrackIndex != track) return@withContext null
      extractor.seekTo(maxOf(extractor.sampleTime - 1, 0L), MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
      val units = ArrayDeque<Long>(2)
      while (extractor.sampleTrackIndex == track && extractor.sampleTime <= target) {
        ensureActive()
        if (units.size == 2) units.removeFirst()
        units.addLast(extractor.sampleTime)
        if (!extractor.advance()) break
      }
      prerollUnitOf(units, target)?.let { AudioPreroll(maxOf(it, 0L).microseconds, delay) }
    } catch (unwritable: MediaBytesFileFailure) {
      null
    } catch (unreadable: IOException) {
      null
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (unopened: RuntimeException) {
      null
    } finally {
      extractor.release()
    }
  }

internal fun prerollUnitOf(
  units: List<Long>,
  start: Long,
): Long? {
  val holding = units.indexOfLast { it <= start }
  return if (holding < 0) null else units[maxOf(holding - 1, 0)]
}

internal suspend fun sdPrimariesNamedBy(source: MediaSource): Int? =
  withContext(Dispatchers.IO) {
    val extractor = MediaExtractor()
    try {
      if (!extractor.open(source)) return@withContext null
      val track = extractor.videoTrackIndex() ?: return@withContext null
      val format = extractor.getTrackFormat(track)
      if (!format.containsKey(MediaFormat.KEY_COLOR_STANDARD)) return@withContext null
      when (format.getInteger(MediaFormat.KEY_COLOR_STANDARD)) {
        MediaFormat.COLOR_STANDARD_BT601_NTSC -> SMPTE_C_PRIMARIES
        MediaFormat.COLOR_STANDARD_BT601_PAL -> EBU_PRIMARIES
        else -> null
      }
    } catch (unreadable: IOException) {
      null
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (unopened: RuntimeException) {
      null
    } finally {
      extractor.release()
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

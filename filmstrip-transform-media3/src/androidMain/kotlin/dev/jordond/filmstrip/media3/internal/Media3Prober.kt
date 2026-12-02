package dev.jordond.filmstrip.media3.internal

import android.media.MediaFormat
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.inspector.MediaExtractorCompat
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.internal.MediaProberDecorator
import dev.jordond.filmstrip.internal.SourceProber
import dev.jordond.filmstrip.internal.SourceRead
import dev.jordond.filmstrip.internal.platformProber
import dev.jordond.filmstrip.internal.readSource
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.media.audioLanguageOf
import dev.jordond.filmstrip.media.audioTrackIdOf
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.media3.internal.bounds.open
import dev.jordond.filmstrip.media3.internal.bounds.trackIndicesOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import java.util.MissingResourceException

internal class Media3Prober(
  override val decorated: MediaProber = platformProber(),
) : MediaProberDecorator,
  SourceProber {
  override suspend fun read(source: MediaSource): SourceRead =
    when (val probed = decorated.readSource(source)) {
      is SourceRead.Read -> SourceRead.Read(withMedia3Audio(source, probed.info))
      is SourceRead.NoVideoDecoder -> SourceRead.NoVideoDecoder(withMedia3Audio(source, probed.info), probed.error)
      is SourceRead.Failed -> probed
    }

  override suspend fun probe(source: MediaSource): ProbeResult = read(source).toProbeResult()

  private suspend fun withMedia3Audio(
    source: MediaSource,
    info: MediaInfo,
  ): MediaInfo {
    if (info.audioTracks.isEmpty()) return info
    val tracks = media3AudioTracksOf(source, info) ?: return info
    return MediaInfo(info.duration, info.video, tracks, info.isExportable)
  }
}

private suspend fun media3AudioTracksOf(
  source: MediaSource,
  core: MediaInfo,
): List<AudioTrackInfo>? =
  withContext(Dispatchers.IO) {
    val extractor = MediaExtractorCompat()
    try {
      if (!extractor.open(source)) return@withContext null
      val isMovie = extractor.metrics.getString(METRICS_CONTAINER_MIME) in MOVIE_CONTAINERS
      val formats = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
      trackIndicesOf(formats, C.TRACK_TYPE_AUDIO).mapIndexed { ordinal, index ->
        formats[index].audioTrackAt(ordinal, isMovie, core)
      }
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

private fun MediaFormat.audioTrackAt(
  ordinal: Int,
  isMovie: Boolean,
  core: MediaInfo,
): AudioTrackInfo {
  val id = audioTrackIdOf(isMovie, int(MediaFormat.KEY_TRACK_ID)?.toLong(), ordinal)
  val header = if (isMovie) core.audioTracks.firstOrNull { it.id == id } else null
  return AudioTrackInfo(
    id = id,
    codec = trackCodecOf(string(MediaFormat.KEY_MIME).orEmpty()),
    sampleRate = int(MediaFormat.KEY_SAMPLE_RATE) ?: 0,
    channelCount = int(MediaFormat.KEY_CHANNEL_COUNT) ?: 0,
    bitrate = int(MediaFormat.KEY_BIT_RATE)?.takeIf { it > 0 }?.toLong()?.let(::Bitrate),
    language = header?.language ?: audioLanguageOf(string(MediaFormat.KEY_LANGUAGE)?.let(::threeLetterCodeOf)),
    isDefault = header?.isDefault ?: (int(MediaFormat.KEY_IS_DEFAULT) == 1),
  )
}

private fun threeLetterCodeOf(code: String): String =
  try {
    Locale.forLanguageTag(code).isO3Language.ifEmpty { code }
  } catch (unknown: MissingResourceException) {
    code
  }

private fun MediaFormat.int(key: String): Int? = if (containsKey(key)) getInteger(key) else null

private fun MediaFormat.string(key: String): String? = if (containsKey(key)) getString(key) else null

private const val METRICS_CONTAINER_MIME = "android.media.mediaextractor.mime"

private val MOVIE_CONTAINERS = setOf(MimeTypes.VIDEO_MP4, MimeTypes.AUDIO_MP4, MimeTypes.APPLICATION_MP4)

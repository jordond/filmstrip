package dev.jordond.filmstrip.media3.internal.bounds

import android.content.Context
import android.media.MediaExtractor
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.inspector.MediaExtractorCompat
import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

internal suspend fun <T> MediaSource.readExtractor(
  lone: LoneTrack?,
  read: suspend MediaExtractorCompat.() -> T?,
): T? = readOpened({ extractorFor(this, lone) }, { open(it) }, { release() }, read)

internal fun extractorFor(
  source: MediaSource,
  lone: LoneTrack?,
): MediaExtractorCompat =
  if (lone == null) {
    MediaExtractorCompat()
  } else {
    MediaExtractorCompat(
      LoneTrackExtractors(inspectedExtractors(), lone),
      dataSourcesFor(source, FilmstripContext.get()),
    )
  }

internal fun dataSourcesFor(
  source: MediaSource,
  context: Context?,
): DataSource.Factory =
  if (source is MediaSource.Uri && context != null) DefaultDataSource.Factory(context) else FileDataSource.Factory()

internal fun inspectedExtractors(): ExtractorsFactory =
  DefaultExtractorsFactory()
    .setMp4ExtractorFlags(Mp4Extractor.FLAG_EMIT_RAW_MEBX_DATA)
    .setFragmentedMp4ExtractorFlags(FragmentedMp4Extractor.FLAG_EMIT_RAW_MEBX_DATA)
    .setDisableArtworkMetadata(true)
    .setMp3ExtractorFlags(Mp3Extractor.FLAG_DISABLE_ID3_METADATA)
    .setFlacExtractorFlags(FlacExtractor.FLAG_DISABLE_ID3_METADATA)
    .setAdtsExtractorFlags(AdtsExtractor.FLAG_DISABLE_ID3_METADATA)

internal suspend fun <T> MediaSource.readPlatformExtractor(read: suspend MediaExtractor.() -> T?): T? =
  readOpened(::MediaExtractor, { open(it) }, { release() }, read)

internal suspend fun <E, T> MediaSource.readOpened(
  create: () -> E,
  open: E.(MediaSource) -> Boolean,
  release: E.() -> Unit,
  read: suspend E.() -> T?,
): T? {
  val source = this
  return withContext(Dispatchers.IO) {
    val extractor = create()
    try {
      if (extractor.open(source)) extractor.read() else null
    } catch (unwritable: MediaBytesFileFailure) {
      null
    } catch (unreadable: IOException) {
      null
    } finally {
      extractor.release()
    }
  }
}

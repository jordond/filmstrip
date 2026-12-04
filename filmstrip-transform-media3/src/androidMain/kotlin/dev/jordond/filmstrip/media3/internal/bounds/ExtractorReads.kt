package dev.jordond.filmstrip.media3.internal.bounds

import android.media.MediaExtractor
import androidx.media3.inspector.MediaExtractorCompat
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

internal suspend fun <T> MediaSource.readExtractor(read: suspend MediaExtractorCompat.() -> T?): T? =
  readOpened(::MediaExtractorCompat, { open(it) }, { release() }, read)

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

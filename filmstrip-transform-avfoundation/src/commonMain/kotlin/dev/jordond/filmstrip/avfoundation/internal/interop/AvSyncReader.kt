package dev.jordond.filmstrip.avfoundation.internal.interop

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.avfoundation.internal.urlOf
import dev.jordond.filmstrip.internal.SourceLeases
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.tracksWithMediaType
import kotlin.concurrent.Volatile

/**
 * Reads the sync samples around a time from sources it keeps open between reads.
 *
 * Holds the video track of each source it has read, so a run of reads on one source opens it once. Each read walks the
 * samples inside the reach its [KeyAsk] carries and no further. A reader that has been closed reads nothing.
 *
 * @param bytesRoot The directory a source of bytes is written to before AVFoundation opens it.
 */
@InternalFilmstripApi
@OptIn(ExperimentalForeignApi::class)
public class AvSyncReader(
  private val bytesRoot: String,
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val lock = Mutex()
  private val open = mutableMapOf<MediaSource, AVAssetTrack?>()
  private val leases = SourceLeases()

  @Volatile
  private var closed = false

  /**
   * The sync samples of [source] on either side of the time [ask] names, read inside the reach [ask] carries.
   *
   * Null for a source with no sync samples, one that cannot be opened and a reader that is closed.
   */
  public suspend fun read(
    source: MediaSource,
    ask: KeyAsk,
  ): SyncNeighbours? {
    if (source.heldFor != null || closed) return null
    val read = scope.async { lock.withLock { if (closed) null else readOpen(source, ask) } }
    try {
      return read.await()
    } catch (cancelled: CancellationException) {
      currentCoroutineContext().ensureActive()
      return null
    } finally {
      if (!read.isCompleted) read.cancel()
    }
  }

  /**
   * Cancels every read under way or queued and drops every source this reader holds open.
   */
  public fun close() {
    closed = true
    scope.cancel()
    leases.close()
  }

  private suspend fun readOpen(
    source: MediaSource,
    ask: KeyAsk,
  ): SyncNeighbours? {
    val track = if (source in open) open[source] else openTrack(source).also { open[source] = it }
    track ?: return null
    return try {
      val before = track.syncSampleAtOrBefore(ask.at, floor = ask.from)
      val after = track.syncSampleAfter(ask.at, ceiling = ask.to)
      SyncNeighbours(before, after)
    } catch (unreadable: AvLoweringFailure) {
      null
    }
  }

  private suspend fun openTrack(source: MediaSource): AVAssetTrack? =
    withContext(Dispatchers.IO) {
      val url =
        try {
          leases.urlOf(source, bytesRoot)
        } catch (_: AvLoweringFailure) {
          return@withContext null
        } catch (_: MediaBytesFileFailure) {
          return@withContext null
        }
      AVURLAsset(uRL = url, options = null).tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack
    }
}

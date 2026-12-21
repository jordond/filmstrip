package dev.jordond.filmstrip.media3.internal.bounds

import androidx.media3.inspector.MediaExtractorCompat
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal fun MediaExtractorCompat.syncBefore(
  track: Int,
  at: Duration,
  from: Duration = Duration.ZERO,
): Duration? {
  selectTrack(track)
  seekTo(at.inWholeMicroseconds, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
  return sampleTime.takeIf { it >= 0 }?.microseconds?.takeIf { it <= at && it >= from }
}

internal fun MediaExtractorCompat.syncNeighbours(
  track: Int,
  ask: KeyAsk,
): SyncNeighbours {
  val before = syncBefore(track, ask.at, ask.from)
  seekTo(ask.at.inWholeMicroseconds + 1, MediaExtractorCompat.SEEK_TO_NEXT_SYNC)
  val after = sampleTime.takeIf { it >= 0 }?.microseconds?.takeIf { it > ask.at && it <= ask.to }
  return SyncNeighbours(before, after)
}

/**
 * The sync samples of this source on either side of the time [ask] names, read inside the reach [ask] carries.
 *
 * Opens the source for the one read. Null for a source with no sync samples or one that cannot be opened.
 */
@InternalFilmstripApi
public suspend fun MediaSource.syncNeighbours(ask: KeyAsk): SyncNeighbours? {
  if (heldFor != null) return null
  return readExtractor(LoneTrack.Video) {
    val track = videoTrackIndex() ?: return@readExtractor null
    syncNeighbours(track, ask)
  }
}

internal interface KeyExtractor {
  suspend fun neighbours(ask: KeyAsk): SyncNeighbours?

  fun release()
}

private class HeldExtractor(
  private val extractor: MediaExtractorCompat,
  private val track: Int,
) : KeyExtractor {
  override suspend fun neighbours(ask: KeyAsk): SyncNeighbours? = extractor.syncNeighbours(track, ask)

  override fun release() = extractor.release()
}

private fun openHeld(source: MediaSource): KeyExtractor? {
  val extractor = extractorFor(source, LoneTrack.Video)
  var track: Int? = null
  try {
    track = if (extractor.open(source)) extractor.videoTrackIndex() else null
  } finally {
    if (track == null) extractor.release()
  }
  return track?.let { HeldExtractor(extractor, it) }
}

/**
 * Reads the sync samples around a time from sources it keeps open between reads.
 *
 * Holds one extractor for each source it has read, so a run of reads on one source opens it once. A read that its
 * caller stops waiting for carries on until the extractor answers, and the reads behind it wait their turn. [close]
 * cancels the reads under way and queued, and releases every extractor as the read under way ends. A reader that has
 * been closed reads nothing.
 */
@InternalFilmstripApi
public class Media3SyncReader internal constructor(
  private val opener: (MediaSource) -> KeyExtractor?,
  private val lock: Mutex,
) {
  public constructor() : this(::openHeld, Mutex())

  internal constructor(opener: (MediaSource) -> KeyExtractor?) : this(opener, Mutex())

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val releasing = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val open = mutableMapOf<MediaSource, KeyExtractor>()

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
   * Cancels every read under way or queued and releases every source this reader holds open. Returns at once, and the
   * sources are released as soon as the read under way lets go of them.
   */
  public fun close() {
    closed = true
    scope.cancel()
    releasing.launch { lock.withLock { releaseAll() } }
  }

  private suspend fun readOpen(
    source: MediaSource,
    ask: KeyAsk,
  ): SyncNeighbours? =
    try {
      val held = open[source] ?: opener(source)?.also { open[source] = it }
      held?.neighbours(ask)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (unreadable: RuntimeException) {
      open.remove(source)?.release()
      null
    } catch (unreadable: IOException) {
      open.remove(source)?.release()
      null
    } finally {
      if (closed) releaseAll()
    }

  private fun releaseAll() {
    open.values.forEach { it.release() }
    open.clear()
  }
}

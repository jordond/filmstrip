package dev.jordond.filmstrip.transform.internal.probe

import dev.jordond.filmstrip.internal.SourceProber
import dev.jordond.filmstrip.internal.SourceRead
import dev.jordond.filmstrip.internal.readSource
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class ProbeCache(
  private val prober: MediaProber,
) : SourceProber {
  private val gate = Mutex()
  private val held = mutableMapOf<MediaSource, SourceRead>()
  private val reads = mutableMapOf<MediaSource, Mutex>()

  override suspend fun read(source: MediaSource): SourceRead {
    cached(source)?.let { return it }

    return lockFor(source).withLock {
      cached(source)?.let { return@withLock it }

      val result = prober.readSource(source)
      if (result !is SourceRead.Failed) gate.withLock { held[source] = result }
      result
    }
  }

  private suspend fun cached(source: MediaSource): SourceRead? = gate.withLock { held[source] }

  private suspend fun lockFor(source: MediaSource): Mutex = gate.withLock { reads.getOrPut(source) { Mutex() } }
}

package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.DerivedLease
import dev.jordond.filmstrip.media.MediaSource
import platform.Foundation.NSURL
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * The claims one consumer holds on the files made for its sources, such as an engine, an export or a probe.
 *
 * A source AVFoundation can't open as it is becomes a remuxed file, which stays on disk while a claim on it is open.
 * A consumer opens its sources through one of these and closes it when it no longer reads them, which gives every claim
 * back at once. Closing it more than once counts once, and a claim added after it closed is given back at once.
 *
 * It also remembers the URL each source was opened as, so the consumer reads the file it holds a claim on and not
 * another one made for the same source since.
 */
@InternalFilmstripApi
@OptIn(ExperimentalAtomicApi::class)
public class SourceLeases : AutoCloseable {
  private val held = AtomicReference<List<DerivedLease>?>(emptyList())
  private val opened = AtomicReference<Map<MediaSource, NSURL>>(emptyMap())

  /**
   * Keeps [lease] until this is closed, unless a claim on the same file is already kept, which makes [lease] redundant.
   */
  public fun hold(lease: DerivedLease) {
    while (true) {
      val before = held.load()
      if (before == null) {
        lease.close()
        return
      }
      if (before.any { it.path == lease.path }) {
        lease.close()
        return
      }
      if (held.compareAndSet(before, before + lease)) return
    }
  }

  /**
   * Notes that [source] was opened as [url].
   */
  public fun opened(
    source: MediaSource,
    url: NSURL,
  ) {
    while (true) {
      val before = opened.load()
      if (opened.compareAndSet(before, before + (source to url))) return
    }
  }

  /**
   * The URL [source] was last opened as through this, or null when it was not.
   */
  public fun openedAs(source: MediaSource): NSURL? = opened.load()[source]

  /**
   * Gives back every claim.
   *
   * A claim that fails to give itself back does not stop the others. The first failure is thrown once every claim has
   * been given back, with the later ones added to it as suppressed.
   */
  override fun close() {
    while (true) {
      val before = held.load() ?: return
      if (held.compareAndSet(before, null)) {
        var failure: Throwable? = null
        before.forEach { lease ->
          try {
            lease.close()
          } catch (thrown: Throwable) {
            val first = failure
            if (first == null) failure = thrown else first.addSuppressed(thrown)
          }
        }
        failure?.let { throw it }
        return
      }
    }
  }
}

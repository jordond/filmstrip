package dev.jordond.filmstrip.media3.internal.still

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effect.Degradation

/**
 * Collects the limits met while decoding stills.
 *
 * A decode runs on a loader's own thread, so [report] and [reported] are safe to call from any thread.
 *
 * @param onReported Called with each limit the first time its message is reported.
 */
@InternalFilmstripApi
public class StillLimits(
  private val onReported: (Degradation) -> Unit = {},
) {
  private val seen = LinkedHashMap<String, Degradation>()

  /**
   * Records [limit], and calls the listener when no limit with its message was reported before.
   */
  public fun report(limit: Degradation) {
    val fresh =
      synchronized(seen) {
        if (seen.containsKey(limit.message)) false else seen.put(limit.message, limit) == null
      }
    if (fresh) onReported(limit)
  }

  /**
   * Forgets every limit reported so far, so the next report of one is announced again.
   */
  public fun reset() {
    synchronized(seen) { seen.clear() }
  }

  /**
   * Every limit reported so far, in the order they first came.
   */
  public fun reported(): List<Degradation> = synchronized(seen) { seen.values.toList() }
}

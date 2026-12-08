package dev.jordond.filmstrip.transform.internal

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import kotlin.time.Duration

/**
 * What a backend is asked to read about the sync samples around one source time.
 *
 * A backend reads sync samples inside [from] and [to] and nothing outside them, so the reach is the same on every
 * backend and none of them works it out for itself.
 *
 * @property at The source time the sync samples are read around.
 * @property from The earliest source time a sync sample may have to count.
 * @property to The latest source time a sync sample may have to count.
 */
@InternalFilmstripApi
@Poko
public class KeyAsk(
  public val at: Duration,
  public val from: Duration,
  public val to: Duration,
)

/**
 * The sync samples on either side of a [KeyAsk]'s time.
 *
 * @property before The last sync sample at or before [KeyAsk.at] and at or after [KeyAsk.from], or null when there is
 *   none in reach.
 * @property after The first sync sample after [KeyAsk.at] and at or before [KeyAsk.to], or null when there is none in
 *   reach.
 */
@InternalFilmstripApi
@Poko
public class SyncNeighbours(
  public val before: Duration?,
  public val after: Duration?,
)

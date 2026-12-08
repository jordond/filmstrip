package dev.jordond.filmstrip.avfoundation.internal.composition

import dev.jordond.filmstrip.InternalFilmstripApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/**
 * Runs [build] on `Dispatchers.IO` and hands the composition it made to the caller.
 *
 * A caller cancelled as the build returns would lose the composition and the claims it holds on remuxed files, so a
 * composition that is not handed over is discarded before the cancellation is thrown.
 *
 * @param build Builds the composition.
 * @return The composition, which the caller now owns and discards.
 */
@InternalFilmstripApi
public suspend fun builtOnIo(build: suspend () -> AvComposition): AvComposition {
  var built: AvComposition? = null
  var handedOver = false
  try {
    withContext(Dispatchers.IO) { built = build() }
    handedOver = true
    return checkNotNull(built)
  } finally {
    if (!handedOver) built?.discard()
  }
}

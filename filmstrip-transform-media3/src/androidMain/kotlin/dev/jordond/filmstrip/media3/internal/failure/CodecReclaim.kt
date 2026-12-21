package dev.jordond.filmstrip.media3.internal.failure

import android.media.MediaCodec
import dev.jordond.filmstrip.InternalFilmstripApi
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Tells whether this throwable, or a cause under it, says the system took its codec back.
 *
 * Android reclaims a codec from an app that lost priority, and the next call on that codec fails. A
 * [MediaCodec.CodecException] with [MediaCodec.CodecException.ERROR_RECLAIMED] says so directly. Most codecs only say
 * it in the message, like `Released by resource manager`, or by refusing a call at the `Released` state.
 *
 * @return True when any level of the chain reads as a reclaimed codec.
 */
@InternalFilmstripApi
public fun Throwable.wasReclaimed(): Boolean {
  val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
  return generateSequence(this) { it.cause }.takeWhile(seen::add).any { level ->
    (level as? MediaCodec.CodecException)?.errorCode == MediaCodec.CodecException.ERROR_RECLAIMED ||
      RECLAIMED_MESSAGES.any { level.message?.contains(it) == true }
  }
}

private val RECLAIMED_MESSAGES =
  listOf(
    "Released by resource manager",
    "at Released state",
    "during release()",
  )

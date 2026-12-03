package dev.jordond.filmstrip.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import dev.jordond.filmstrip.player.VideoPlayer
import kotlin.time.Duration

/**
 * The three calls a scrubbing gesture makes, in order.
 *
 * Call [beginScrub] on touch down, [scrubTo] on every drag delta and [endScrub] on touch up.
 * Between the first and the last the engine relaxes seek accuracy to keep up with the finger, and
 * the last one settles on the exact frame under it. A gesture that never calls [beginScrub]
 * seeks nothing, since [scrubTo] is ignored outside a gesture.
 *
 * Built by [rememberScrubState], either over a [VideoPlayer] or over a host's own transport.
 */
@Stable
public class ScrubState internal constructor(
  private val onBegin: () -> Unit,
  private val onSeek: (Duration) -> Unit,
  private val onEnd: () -> Unit,
) {
  /**
   * Whether a gesture is in flight.
   */
  public var isScrubbing: Boolean by mutableStateOf(false)
    private set

  /**
   * Enters scrubbing mode. Repeating it during a gesture does nothing.
   */
  public fun beginScrub() {
    if (isScrubbing) return
    isScrubbing = true
    onBegin()
  }

  /**
   * Moves the playhead to [position]. Ignored outside a gesture.
   */
  public fun scrubTo(position: Duration) {
    if (!isScrubbing) return
    onSeek(position)
  }

  /**
   * Leaves scrubbing mode and settles on the frame the gesture ended on.
   */
  public fun endScrub() {
    if (!isScrubbing) return
    isScrubbing = false
    onEnd()
  }
}

/**
 * Remembers the scrub protocol for [player].
 *
 * @param player The player the gesture drives.
 * @return State keyed to [player], the same instance across recompositions.
 */
@Composable
public fun rememberScrubState(player: VideoPlayer): ScrubState =
  remember(player) { ScrubState(player::beginScrub, player::seekTo, player::endScrub) }

/**
 * Remembers the scrub protocol for a transport the host drives itself.
 *
 * For a host seeking something other than a [VideoPlayer], such as a preview it renders on its own
 * clock. [onBeginScrub] and [onEndScrub] are where a host relaxes and restores its own seek accuracy, and a
 * host with nothing to relax leaves them out.
 *
 * ```
 * val scrub = rememberScrubState(onScrubTo = { player.seekTo(it) })
 * ```
 *
 * @param onScrubTo Called with the position the gesture is over, on every delta.
 * @param onBeginScrub Called once as the gesture starts.
 * @param onEndScrub Called once as the gesture ends, after the last [onScrubTo].
 * @return State that is the same instance across recompositions, calling whichever callbacks the
 * last composition passed.
 */
@Composable
public fun rememberScrubState(
  onScrubTo: (Duration) -> Unit,
  onBeginScrub: () -> Unit = {},
  onEndScrub: () -> Unit = {},
): ScrubState {
  val currentScrubTo by rememberUpdatedState(onScrubTo)
  val currentBegin by rememberUpdatedState(onBeginScrub)
  val currentEnd by rememberUpdatedState(onEndScrub)

  return remember { ScrubState({ currentBegin() }, { currentScrubTo(it) }, { currentEnd() }) }
}

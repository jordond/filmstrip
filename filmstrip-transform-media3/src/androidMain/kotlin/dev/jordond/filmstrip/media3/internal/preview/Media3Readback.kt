package dev.jordond.filmstrip.media3.internal.preview

import androidx.media3.common.Effect
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.ShutterHead
import dev.jordond.filmstrip.media3.internal.SlotRestamp
import dev.jordond.filmstrip.media3.internal.alpha.AlphaJoinHead
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * One clip and the whole chain a frame reader runs over it.
 *
 * @property span Where the clip sits on the composition's timeline.
 * @property effects The clip's own chain and the composition's, in the order a frame goes through
 *   them, on the composition's clock.
 * @property mixedIn What a reader draws first, in order, each through its own chain alone, for [effects] to mix in:
 * the clip on the other lane inside a transition, then each layer drawn at this time. Empty when the clip is drawn
 * alone.
 */
@InternalFilmstripApi
public class Media3Readback(
  public val span: Media3Span,
  public val effects: List<Effect>,
  public val mixedIn: List<Media3Readback>,
) {
  /**
   * The composition time a frame a reader answers with at [framePositionMs] into the item is drawn at.
   *
   * A reader floors its answer to the millisecond, and a slowed clip stretches each millisecond over many of the
   * composition's. So a frame the span shows is taken at its own position, which sits in the millisecond answered, and
   * drawn where the span writes it. Only a frame the span never shows, which a seek to the nearest sync sample can land
   * on, is taken at the millisecond.
   */
  public fun compositionTimeOf(framePositionMs: Long): Duration {
    val reported = framePositionMs.milliseconds
    val found = span.shown.binarySearch { (_, position) -> position.compareTo(reported) }
    val first = span.shown.getOrNull(if (found >= 0) found else -found - 1)?.second
    val shown = first?.takeIf { it < reported + 1.milliseconds }
    return span.clock.compositionTimeOf(shown ?: reported)
  }
}

internal fun Media3Span.readbackChain(
  compositionEffects: List<Effect>,
  slot: SlotRestamp?,
): List<Effect> {
  if (still) return effects + compositionEffects
  val (heads, rest) = effects.partition { it is AlphaJoinHead || it is ShutterHead }
  val chain = rest + compositionEffects
  val onSlot = slot?.let { listOf(it) + chain + it.inverse } ?: chain
  return listOf(clock) + heads + onSlot + clock.itemClock
}

internal fun Media3Span.restampOf(
  position: Duration,
  frameRate: FrameRate,
): SlotRestamp? {
  if (still || shown.isEmpty()) return null
  val written = clock.compositionTimeOf(positionIn(position)).inWholeMicroseconds
  val slot = outputSlotTime(outputSlotOf(position, frameRate), frameRate).inWholeMicroseconds
  return SlotRestamp(written, slot).takeIf { written != slot }
}

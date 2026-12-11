package dev.jordond.filmstrip.media3.internal.preview

import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media3.internal.CompositionClock
import dev.jordond.filmstrip.media3.internal.ShutterHead
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import kotlin.time.Duration

/**
 * Where one clip sits on the composition's timeline, and what its own chain draws.
 *
 * The boundaries are media3's own: each item's presentation duration is read back off the sequence
 * the player runs rather than added up again from the trims, so a reader lands on the same frame
 * the player shows.
 *
 * @property start The composition time this clip starts at.
 * @property end The composition time the next one starts at.
 * @property item The media item, carrying its trim.
 * @property effects The clip's own chain, before the composition's runs.
 * @property still Whether the clip is a single picture rather than a run of samples, either a photo or the transparent
 * still a gap is laid as.
 * @property shown Each frame the item writes, as how far into the span it is written paired with where it sits in the
 * item, in order. Empty when the item runs its own frames at its speed.
 * @property speed The speed steps the item plays through this span at, counted from where the item opens.
 * @property lane The video sequence the clip is laid on: the primary track's lanes first, 0 unless a transition puts
 * it on the second, then each layer's in paint order.
 */
@InternalFilmstripApi
public class Media3Span(
  public val start: Duration,
  public val end: Duration,
  public val item: MediaItem,
  public val effects: List<Effect>,
  public val still: Boolean,
  public val shown: List<Pair<Duration, Duration>>,
  public val speed: SpeedSteps,
  public val lane: Int,
) {
  /**
   * Whether this clip is on screen at [time].
   */
  public fun covers(time: Duration): Boolean = time in start..<end

  private val shutter: ShutterHead? get() = effects.firstNotNullOfOrNull { it as? ShutterHead }

  /**
   * The composition time of the frame that the motion of the one shown at [time] is measured from, or null when that
   * one stays sharp.
   */
  public fun shutterReferenceOf(time: Duration): Duration? =
    shutter?.frames?.referenceOf(indexAt(time))?.let { start + shown[it].first }

  internal fun seekReferenceOf(time: Duration): Duration? {
    val head = shutter ?: return null
    val index = indexAt(time)
    if (head.frames.keptReferenceOf(index, head.kept) != null) return null
    return head.frames.seekReferenceOf(index)?.let { start + shown[it].first }
  }

  internal fun framesFedIn(rangeUs: LongRange): Int {
    val head = shutter ?: return shown.count { (at, _) -> (start + at).inWholeMicroseconds in rangeUs }
    return head.frames.fedUs.count { head.frames.startUs + it in rangeUs }
  }

  private fun indexAt(time: Duration): Int {
    val found = shown.binarySearch { (written, _) -> written.compareTo(time - start) }
    return if (found >= 0) found else (-found - 2).coerceAtLeast(0)
  }

  internal val clock: CompositionClock by lazy { CompositionClock(start, speed, shown) }

  /**
   * Where [time] falls inside the trimmed item, which is what a frame reader seeks to.
   *
   * With [shown] frames that is the position of the one written last at or before [time], which is the frame the
   * export shows there.
   */
  public fun positionIn(time: Duration): Duration {
    val offset = time - start
    if (shown.isEmpty()) {
      return speed.sourceOffsetAt(offset).coerceIn(Duration.ZERO, speed.sourceOffsetAt(end - start))
    }
    return shown[indexAt(time)].second
  }
}

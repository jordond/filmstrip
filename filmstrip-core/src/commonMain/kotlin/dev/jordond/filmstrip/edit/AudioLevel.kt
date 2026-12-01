package dev.jordond.filmstrip.edit

import dev.drewhamilton.poko.Poko
import kotlin.time.Duration

/**
 * What to do with one clip's or one track's audio.
 *
 * Narrower than [AudioSpec]: a clip or a track can only scale its audio. Dropping the audio track,
 * or keeping audio while dropping video, is set on the composition. Levels multiply down the scopes
 * and are not capped, so a gain above `1f` boosts, and a [Mute] at any of them silences everything
 * below it. A gain is finite and zero or more.
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public sealed interface AudioLevel {
  /**
   * Take the level from the enclosing scope, which is the track for a clip and the composition for
   * a track.
   */
  public data object Inherit : AudioLevel

  /**
   * Contribute silence, without changing timing or the output's track count.
   */
  public data object Mute : AudioLevel

  /**
   * Contribute at a scaled gain.
   *
   * @property gain The scale to apply, where `1f` is unchanged, `0f` matches [Mute] and anything
   *   above `1f` boosts. Finite and zero or more.
   * @throws IllegalArgumentException when [gain] is negative or not finite.
   */
  @Poko
  public class Volume(
    public val gain: Float,
  ) : AudioLevel {
    init {
      requireUsableGain(gain)
    }
  }

  /**
   * Contribute at a gain that moves over time.
   *
   * The gain ramps linearly between neighbouring points, and holds flat before the first and after
   * the last. Two points rising from zero are a fade in, two falling to zero anchored at the end
   * are a fade out, and a dip in the middle is a duck under whatever else is playing. No points at
   * all leaves the enclosing scope's level alone.
   *
   * A curve that is not a straight line is written as more points. Nothing here is smoothed, so
   * what a backend applies is the polyline as given.
   *
   * @property points Where the gain is pinned. Times are read against the scope this level is set
   *   on, which is the trimmed clip for a clip and the whole run a track covers. A looping track
   *   covers every pass, so a point anchored to its end lands where the composition ends.
   */
  @Poko
  public class Envelope(
    public val points: List<EnvelopePoint>,
  ) : AudioLevel
}

/**
 * One pinned gain in an [AudioLevel.Envelope].
 *
 * @property at How far this point sits from the edge named by [from]. Zero or later.
 * @property gain The scale here, where `1f` is unchanged, `0f` is silence and anything above `1f`
 *   boosts. Finite and zero or more.
 * @property from Which edge of the scope [at] is measured from.
 * @throws IllegalArgumentException when [at] is negative, or [gain] is negative or not finite.
 */
@Poko
public class EnvelopePoint(
  public val at: Duration,
  public val gain: Float,
  public val from: EnvelopeAnchor = EnvelopeAnchor.Start,
) {
  init {
    require(at >= Duration.ZERO) { "An envelope point sits at zero or later from its edge, got $at." }
    requireUsableGain(gain)
  }
}

/**
 * Which edge of a clip or track an [EnvelopePoint] is measured from.
 *
 * How long a scope runs is only known once its sources have been probed, so a point that has to
 * land at the end is written against [End] and placed when the plan settles the length.
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public enum class EnvelopeAnchor {
  /**
   * Measured forward from the start of the scope, so zero is its first sample.
   */
  Start,

  /**
   * Measured back from the end of the scope, so zero is its last sample.
   */
  End,
}

/**
 * What to do with the composition's audio, once every track has been mixed.
 *
 * [Mute] keeps a silent track in the output, [Remove] writes no audio track at all. To quieten one
 * clip or one track rather than the whole edit, see [AudioLevel].
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public sealed interface AudioSpec {
  /**
   * Pass audio through unchanged.
   */
  public data object Keep : AudioSpec

  /**
   * Keep the track and write silence, preserving track count and timing.
   */
  public data object Mute : AudioSpec

  /**
   * Drop the audio track entirely. A different operation from [Mute].
   */
  public data object Remove : AudioSpec

  /**
   * Keep audio and drop video.
   */
  public data object AudioOnly : AudioSpec

  /**
   * Keep the track at a scaled gain. Unlike a player's volume, this reaches the exported file.
   *
   * @property gain The scale to apply, where `1f` is unchanged, `0f` matches [Mute] and anything
   *   above `1f` boosts. Finite and zero or more.
   * @throws IllegalArgumentException when [gain] is negative or not finite.
   */
  @Poko
  public class Volume(
    public val gain: Float,
  ) : AudioSpec {
    init {
      requireUsableGain(gain)
    }
  }
}

// A gain scales audio, so any finite value from zero up. Nothing caps it, since levels multiply down the scopes.
private fun requireUsableGain(gain: Float) {
  require(gain.isFinite() && gain >= 0f) { "A gain is finite and zero or more, got $gain." }
}

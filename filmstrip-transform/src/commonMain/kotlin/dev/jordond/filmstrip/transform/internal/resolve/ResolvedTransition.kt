package dev.jordond.filmstrip.transform.internal.resolve

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.motion.Easing

/**
 * One side of a transition, as the planner hands it to a backend on a [ResolvedClip].
 *
 * A fade through a colour is two of these, one on the outgoing clip toward the colour and one on the incoming clip
 * away from it. Each is a mix with a colour, so its [kind] is the mix and never the fade through.
 *
 * @property kind The kind of the mix. Never a fade through.
 * @property window Where the mix runs, on the composition timeline. A pass the composition's end cuts keeps the whole
 *   window of its edge.
 * @property slots The output slots of [window], counted once from the frame rate so every backend draws the same ones.
 * @property easing How the share of the later side moves across [slots].
 * @property partner What sits on the other side of the mix.
 */
@InternalFilmstripApi
@Poko
public class ResolvedTransition(
  public val kind: TransitionKind,
  public val window: TimeRange,
  public val slots: LongRange,
  public val easing: Easing,
  public val partner: TransitionPartner,
)

/**
 * What a [ResolvedTransition] mixes its clip with.
 */
@InternalFilmstripApi
public sealed interface TransitionPartner {
  /**
   * A flat colour, the colour of a fade through or the colour a gap shows.
   *
   * @property color The colour, opaque.
   */
  @InternalFilmstripApi
  @Poko
  public class Colour(
    public val color: ArgbColor,
  ) : TransitionPartner

  /**
   * What is drawn beneath the clip's track, the layers below it and the primary track.
   */
  @InternalFilmstripApi
  public data object Beneath : TransitionPartner

  /**
   * Another clip of the same track.
   *
   * @property index The partner's place in [ResolvedTrack.clips].
   */
  @InternalFilmstripApi
  @Poko
  public class Clip(
    public val index: Int,
  ) : TransitionPartner
}

/**
 * Whether this plan lays the same timeline as [other], with every clip in the same slot, every transition equal and a
 * layer on the same tracks.
 *
 * A change of an effect's parameter can still flip a fold or move a span, so a graph built for one plan only stands in
 * for the other when this holds. The effects, the gain and the output format are left out.
 */
@InternalFilmstripApi
public fun ResolvedComposition.laysLike(other: ResolvedComposition): Boolean =
  tracks.size == other.tracks.size &&
    tracks.zip(other.tracks).all { (mine, theirs) ->
      (mine.layer == null) == (theirs.layer == null) &&
        mine.clips.size == theirs.clips.size &&
        mine.clips.zip(theirs.clips).all { (a, b) ->
          a.span == b.span && a.transitionIn == b.transitionIn && a.transitionOut == b.transitionOut
        }
    }

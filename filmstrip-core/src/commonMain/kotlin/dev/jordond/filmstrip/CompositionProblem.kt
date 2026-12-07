package dev.jordond.filmstrip

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.export.AdjustmentKind

/**
 * What about an edit [FilmstripError.InvalidComposition] refused.
 */
public sealed interface CompositionProblem {
  /**
   * The composition has no tracks.
   */
  public data object NoTracks : CompositionProblem

  /**
   * The primary track carries a [dev.jordond.filmstrip.edit.LayerPlacement]. It sets the output frame and covers all
   * of it, so only a later track can be placed.
   */
  public data object PrimaryTrackPlaced : CompositionProblem

  /**
   * The primary track has no clips, or lays none of them before the composition ends.
   */
  public data object PrimaryTrackEmpty : CompositionProblem

  /**
   * The primary track, or a clip on it, carries no video, so there is no picture to encode or to size the output
   * from.
   */
  public data object NoPrimaryVideo : CompositionProblem

  /**
   * Every track loops, so nothing bounds the composition's length.
   */
  public data object EveryTrackLoops : CompositionProblem

  /**
   * No stream survives what the composition and the spec ask for, so the output would hold nothing.
   */
  public data object NothingToEncode : CompositionProblem

  /**
   * The primary track holds only solids, which have no size of their own, and the composition gives no fixed frame.
   */
  public data object FrameNeeded : CompositionProblem

  /**
   * A clip asks for an audio track its source does not carry.
   */
  public data object UnknownAudioTrack : CompositionProblem

  /**
   * A clip's trim keeps no frames, or its speed leaves it no time on the timeline.
   */
  public data object TrimEmpty : CompositionProblem

  /**
   * An audio level envelope has a point past the span of the clip or track it is on.
   */
  public data object LevelOutsideSpan : CompositionProblem

  /**
   * A clip's or a track's fades are longer together than the span they fade.
   */
  public data object FadesOverlap : CompositionProblem

  /**
   * A looping track lays more passes than one track is allowed.
   */
  public data object TooManyLoopPasses : CompositionProblem

  /**
   * What the spec asks of HDR cannot be met by the sources' grades, the effects or this device.
   */
  public data object HdrGradeConflict : CompositionProblem

  /**
   * The blurred fill cannot be drawn as asked on this backend.
   */
  public data object FillBlur : CompositionProblem

  /**
   * A frame call asked for an output height of zero or less.
   */
  public data object HeightNotPositive : CompositionProblem

  /**
   * The edit needs something past a limit of this backend's own, such as a rotation it cannot bake or more canvases
   * than it draws.
   */
  public data object BackendLimit : CompositionProblem

  /**
   * Transitions on a clip meet, so the lead into it and the tail out of it together run longer than the clip.
   */
  public data object TransitionsOverlap : CompositionProblem

  /**
   * A clip carries a transition out and is not the last clip of a track that plays once, so another clip follows it.
   */
  public data object TransitionOutNotLast : CompositionProblem

  /**
   * A transition asks for something this backend cannot draw.
   */
  public data object TransitionUnsupported : CompositionProblem

  /**
   * The spec is strict and the backend would have had to change what it asked for.
   *
   * @property kind The kind of change the backend would have made.
   */
  @Poko
  public class StrictRefused(
    public val kind: AdjustmentKind,
  ) : CompositionProblem
}

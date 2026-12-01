package dev.jordond.filmstrip.player

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.export.Adjustment
import kotlin.time.Duration

/**
 * Something that happened, delivered once.
 *
 * Events are edge-triggered and lossless, so drive anything that advances the session from them:
 * looping at the out point, auto-advance, analytics. Passive UI reads [PlayerState] instead.
 *
 * Delivered with no replay, so subscribe before issuing commands.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface PlaybackEvent {
  /**
   * Playback reached the end of the composition.
   *
   * @property finalPosition Where the playhead stopped.
   * @property duration The composition's duration.
   */
  @Poko
  public class Ended(
    public val finalPosition: Duration,
    public val duration: Duration,
  ) : PlaybackEvent

  /**
   * A seek landed and its frame was presented.
   *
   * @property position Where the seek landed. For a seek that ran, the output slot nearest the request on an exact
   * seek, or the slot of the frame the platform shows for a relaxed one, which can sit either side of the request. For
   * one a newer seek replaced before it ran, the position it asked for.
   */
  @Poko
  public class SeekCompleted(
    public val position: Duration,
  ) : PlaybackEvent

  /**
   * The first frame of a newly set composition reached the surface.
   *
   * The signal to stop showing whatever was on screen before.
   */
  public data object FirstFrameRendered : PlaybackEvent

  /**
   * A loop range wrapped around.
   *
   * Sent each time playback passes the range's last frame and jumps back to its first. When the composition ends
   * inside the range this is sent at that end in place of [Ended].
   *
   * @property range The range that wrapped, as it was set. A range with no end, or one ending past the composition,
   * carries its own end rather than the duration it was held to.
   */
  @Poko
  public class RangeLooped(
    public val range: TimeRange,
  ) : PlaybackEvent

  /**
   * A shuttle ran into an end of what it may show and is holding the frame there.
   *
   * Sent once each time the shuttle arrives, and straight away when it begins at the edge it is heading for. The
   * shuttle is still on. See [PlayerTransport.beginShuttle].
   *
   * @property edge Which end it reached.
   * @property position The position of the frame it is holding.
   */
  @Poko
  public class ShuttleReachedEdge(
    public val edge: ShuttleEdge,
    public val position: Duration,
  ) : PlaybackEvent

  /**
   * Playback failed.
   *
   * @property error Why it failed.
   */
  @Poko
  public class Failed(
    public val error: PlaybackError,
  ) : PlaybackEvent

  /**
   * Something outside filmstrip changed whether playback is wanted, such as an audio-focus loss, a
   * route change, or the system pausing the app.
   *
   * @property playWhenReady Whether playback is wanted after the change.
   */
  @Poko
  public class ExternalPlayWhenReadyChanged(
    public val playWhenReady: Boolean,
  ) : PlaybackEvent

  /**
   * The preview graph had to approximate something.
   *
   * Surface it to the user rather than only logging it.
   *
   * @property adjustments What the graph had to change.
   */
  @Poko
  public class EffectsDegraded(
    public val adjustments: List<Adjustment>,
  ) : PlaybackEvent

  /**
   * The preview had to reduce its own quality to keep up.
   *
   * @property policy The policy now in force.
   * @property message A human-readable description, safe to show and unsuitable for parsing.
   */
  @Poko
  public class QualityDegraded(
    public val policy: PreviewQualityPolicy,
    public val message: String,
  ) : PlaybackEvent

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [PlaybackEvent]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public class Unlisted private constructor() : PlaybackEvent
}

/**
 * An end of the span a shuttle may show.
 *
 * The span is the playback range when one is set, or the whole composition.
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public enum class ShuttleEdge {
  /**
   * The first frame of the span, reached by a shuttle running backwards.
   */
  Start,

  /**
   * The last frame of the span, reached by a shuttle running forwards.
   */
  End,
}

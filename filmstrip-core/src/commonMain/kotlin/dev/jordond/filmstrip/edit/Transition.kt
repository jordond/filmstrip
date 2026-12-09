package dev.jordond.filmstrip.edit

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.motion.Easing
import kotlin.time.Duration

/**
 * How one clip gives way to the next, or to a colour.
 *
 * A transition plays over [duration] and is paced by [easing]. Its sound follows [audio] across the same window.
 *
 * @property kind What the picture does while the transition plays.
 * @property duration How long the transition plays. Finite and above zero.
 * @property easing How the share of the later side grows across [duration].
 * @property audio How the sound of the two sides is blended across [duration].
 * @throws IllegalArgumentException when [duration] is zero, negative or infinite.
 */
@Immutable
@Poko
public class Transition(
  public val kind: TransitionKind,
  public val duration: Duration,
  public val easing: Easing = Easing.Linear,
  public val audio: AudioCrossfade = AudioCrossfade.EqualPower,
) {
  init {
    require(duration.isFinite() && duration > Duration.ZERO) {
      "A transition is finite and above zero, got $duration."
    }
  }

  /**
   * How much earlier the clip this transition leads into opens than the clip before it ends.
   *
   * A dissolve, a wipe, a slide and a push play both clips at once, so it is the whole [duration]. A fade through a
   * colour moves nothing and is zero.
   */
  @OptIn(ExperimentalFilmstripApi::class)
  public val overlap: Duration
    get() =
      when (kind) {
        is TransitionKind.Dissolve,
        is TransitionKind.Wipe,
        is TransitionKind.Slide,
        is TransitionKind.Push,
        -> duration
        is TransitionKind.FadeThrough -> Duration.ZERO
        else -> error("No overlap for transition kind $kind.")
      }

  /**
   * A copy of a different [kind], keeping the rest.
   */
  public fun withKind(kind: TransitionKind): Transition = copy(kind = kind)

  /**
   * A copy that plays for [duration], keeping the rest.
   *
   * @throws IllegalArgumentException when [duration] is zero, negative or infinite.
   */
  public fun withDuration(duration: Duration): Transition = copy(duration = duration)

  /**
   * A copy paced by [easing], keeping the rest.
   */
  public fun withEasing(easing: Easing): Transition = copy(easing = easing)

  /**
   * A copy whose sound is blended by [audio], keeping the rest.
   */
  public fun withAudio(audio: AudioCrossfade): Transition = copy(audio = audio)

  private fun copy(
    kind: TransitionKind = this.kind,
    duration: Duration = this.duration,
    easing: Easing = this.easing,
    audio: AudioCrossfade = this.audio,
  ): Transition = Transition(kind, duration, easing, audio)
}

/**
 * What the picture does while a [Transition] plays.
 *
 * Kinds are added in minor versions, so a `when` over it needs an `else`.
 */
@Immutable
public abstract class TransitionKind internal constructor() {
  /**
   * The two clips overlap and the later one fades in over the earlier one.
   *
   * The clip it leads into opens a whole duration earlier, so the track gets that much shorter.
   *
   * Between two clips Android draws this only on the frame processor pipeline, which `media3Backend(config)` opts in
   * to with `Media3Pipeline.FrameProcessor`.
   */
  @ExperimentalFilmstripApi
  @Immutable
  public data object Dissolve : TransitionKind()

  /**
   * The earlier side fades to [color] over the first half of the duration and the later side fades in from it over the
   * second half. No clip moves.
   *
   * @property color The colour the picture passes through. Opaque.
   * @throws IllegalArgumentException when [color] is not opaque.
   */
  @Immutable
  @Poko
  public class FadeThrough(
    public val color: ArgbColor = ArgbColor.Black,
  ) : TransitionKind() {
    init {
      require(color.alpha == OPAQUE) { "A fade through colour is opaque, got $color." }
    }

    /**
     * A copy that passes through [color].
     *
     * @throws IllegalArgumentException when [color] is not opaque.
     */
    public fun withColor(color: ArgbColor): FadeThrough = copy(color = color)

    private fun copy(color: ArgbColor = this.color): FadeThrough = FadeThrough(color)
  }

  /**
   * The later side is revealed behind a straight edge that sweeps across the frame from [from]. Neither side moves.
   *
   * The clip it leads into opens a whole duration earlier, as for a [Dissolve].
   *
   * Between two clips Android draws this only on the frame processor pipeline, which `media3Backend(config)` opts in
   * to with `Media3Pipeline.FrameProcessor`.
   *
   * @property from The side of the frame the edge starts from.
   */
  @ExperimentalFilmstripApi
  @Immutable
  @Poko
  public class Wipe(
    public val from: TransitionEdge,
  ) : TransitionKind() {
    /**
     * A copy that sweeps from [from].
     */
    public fun withFrom(from: TransitionEdge): Wipe = copy(from = from)

    private fun copy(from: TransitionEdge = this.from): Wipe = Wipe(from)
  }

  /**
   * The later side moves in from [from] and covers the earlier side, which holds still.
   *
   * The clip it leads into opens a whole duration earlier, as for a [Dissolve].
   *
   * Between two clips Android draws this only on the frame processor pipeline, which `media3Backend(config)` opts in
   * to with `Media3Pipeline.FrameProcessor`.
   *
   * @property from The side of the frame the later side enters from.
   */
  @ExperimentalFilmstripApi
  @Immutable
  @Poko
  public class Slide(
    public val from: TransitionEdge,
  ) : TransitionKind() {
    /**
     * A copy that enters from [from].
     */
    public fun withFrom(from: TransitionEdge): Slide = copy(from = from)

    private fun copy(from: TransitionEdge = this.from): Slide = Slide(from)
  }

  /**
   * The later side moves in from [from] and pushes the earlier side out across the opposite side, the two touching.
   *
   * The clip it leads into opens a whole duration earlier, as for a [Dissolve].
   *
   * Between two clips Android draws this only on the frame processor pipeline, which `media3Backend(config)` opts in
   * to with `Media3Pipeline.FrameProcessor`.
   *
   * @property from The side of the frame the later side enters from.
   */
  @ExperimentalFilmstripApi
  @Immutable
  @Poko
  public class Push(
    public val from: TransitionEdge,
  ) : TransitionKind() {
    /**
     * A copy that enters from [from].
     */
    public fun withFrom(from: TransitionEdge): Push = copy(from = from)

    private fun copy(from: TransitionEdge = this.from): Push = Push(from)
  }
}

/**
 * A side of the output frame a [TransitionKind.Wipe], [TransitionKind.Slide] or [TransitionKind.Push] starts from.
 */
public enum class TransitionEdge {
  /**
   * The left side of the frame.
   */
  Start,

  /**
   * The top of the frame.
   */
  Top,

  /**
   * The right side of the frame.
   */
  End,

  /**
   * The bottom of the frame.
   */
  Bottom,
}

/**
 * How the sound of the two sides of a [Transition] is blended across its window.
 */
public enum class AudioCrossfade {
  /**
   * The earlier side falls along a cosine and the later one rises along a sine, so the two keep steady loudness.
   */
  EqualPower,

  /**
   * The earlier side falls in a straight line and the later one rises in a straight line.
   */
  Linear,

  /**
   * The earlier side plays to the middle of the window and the later side takes over from there, with no ramp.
   */
  Cut,
}

private const val OPAQUE: Int = 255

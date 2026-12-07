package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.audio.AudioEffectSpec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import kotlin.time.Duration

/**
 * Scopes filmstrip's builder receivers, so an inner block cannot silently call an outer one's members.
 *
 * Inside a builder a value is set by a function named for the model property it sets, and a list is appended by one
 * function named for that list, taking either a block or values already built. Every function returns its builder.
 */
@DslMarker
public annotation class FilmstripDsl

/**
 * Describes an edit.
 *
 * The value every [dev.jordond.filmstrip.Filmstrip] operation takes. An edit is data, so it is built
 * without an instance and can be handed to any of them.
 *
 * @param block Builds the edit.
 * @return The described edit.
 */
public fun compositionOf(block: CompositionBuilder.() -> Unit): Composition = CompositionBuilder().apply(block).build()

/**
 * Describes one clip of [source], for a caller holding clips outside a composition.
 *
 * @param block Configures the clip.
 * @return The described clip.
 */
public fun clipOf(
  source: MediaSource,
  block: ClipBuilder.() -> Unit = {},
): Clip = ClipBuilder(source).apply(block).build()

/**
 * Describes one track carrying [content], for a caller holding tracks outside a composition.
 *
 * @param block Adds the track's clips and configures it.
 * @return The described track.
 */
public fun trackOf(
  content: TrackContent = TrackContent.AudioAndVideo,
  block: TrackBuilder.() -> Unit,
): Track = TrackBuilder(content).apply(block).build()

/**
 * Describes a list of effects, in the order [block] adds them.
 *
 * @return The described effects.
 */
public fun effectsOf(block: EffectsBuilder.() -> Unit): List<EffectSpec> = EffectsBuilder().apply(block).build()

/**
 * Describes a list of audio effects, in the order [block] adds them.
 *
 * @return The described audio effects.
 */
public fun audioEffectsOf(block: AudioEffectsBuilder.() -> Unit): List<AudioEffectSpec> =
  AudioEffectsBuilder().apply(block).build()

/**
 * Builds a [Composition].
 *
 * [clip] appends to the primary track, which is the only track most edits have, so a single-track
 * composition never names one. [track] adds a layer that plays alongside it.
 *
 * Each list takes a block or values already built, so [clip], [track], [effects] and [audioEffects] each have both
 * forms.
 */
@FilmstripDsl
public class CompositionBuilder internal constructor() {
  private var composition = Composition(tracks = emptyList())
  private val primary = mutableListOf<Clip>()
  private val extraTracks = mutableListOf<Track>()

  /**
   * Appends a clip to the primary track, reading from [source] and configured by [block].
   */
  public fun clip(
    source: MediaSource,
    block: ClipBuilder.() -> Unit = {},
  ): CompositionBuilder = clip(clipOf(source, block))

  /**
   * Appends a still image to the primary track, held for [duration] and configured by [block].
   */
  @ExperimentalFilmstripApi
  public fun image(
    image: ImageSource,
    duration: Duration,
    block: ClipBuilder.() -> Unit = {},
  ): CompositionBuilder = clip(MediaSource.Image(image, duration), block)

  /**
   * Appends [color] to the primary track, held for [duration] and configured by [block].
   */
  public fun solid(
    color: ArgbColor,
    duration: Duration,
    block: ClipBuilder.() -> Unit = {},
  ): CompositionBuilder = clip(MediaSource.Solid(color, duration), block)

  /**
   * Appends an already-built clip to the primary track.
   */
  public fun clip(clip: Clip): CompositionBuilder = apply { primary += clip }

  /**
   * Adds a track that plays alongside the primary one, configured by [block].
   *
   * Tracks paint in the order they are added, over the primary one. Clips added with [clip], [image] or [solid] are
   * the primary track at the bottom wherever this is called. With none of those the first track added is the primary
   * one, which takes no placement. A track whose clips have a picture is a layer drawn over the ones before it, and
   * every track's audio is mixed with the rest.
   *
   * @param content Which media streams this track contributes. A music bed is
   *   [TrackContent.Audio].
   */
  public fun track(
    content: TrackContent = TrackContent.AudioAndVideo,
    block: TrackBuilder.() -> Unit,
  ): CompositionBuilder = track(trackOf(content, block))

  /**
   * Adds an already-built track alongside the primary one.
   */
  public fun track(track: Track): CompositionBuilder = apply { extraTracks += track }

  /**
   * Adds effects that apply to the composited output, after every track's own.
   */
  public fun effects(block: EffectsBuilder.() -> Unit): CompositionBuilder = effects(effectsOf(block))

  /**
   * Adds already-built composition-level effects.
   */
  public fun effects(effects: List<EffectSpec>): CompositionBuilder =
    apply { composition = composition.withEffects(composition.effects + effects) }

  /**
   * Adds audio effects that run on the finished mix, after any already added.
   */
  public fun audioEffects(block: AudioEffectsBuilder.() -> Unit): CompositionBuilder =
    audioEffects(audioEffectsOf(block))

  /**
   * Adds already-built composition-level audio effects.
   */
  public fun audioEffects(audioEffects: List<AudioEffectSpec>): CompositionBuilder =
    apply { composition = composition.withAudioEffects(composition.audioEffects + audioEffects) }

  /**
   * Sets what happens to the composition's audio once every track has been mixed.
   */
  public fun audio(spec: AudioSpec): CompositionBuilder = apply { composition = composition.withAudio(spec) }

  /**
   * Sets what fills the frame where no clip's pixels land.
   */
  public fun fill(fill: Fill): CompositionBuilder = apply { composition = composition.withFill(fill) }

  /**
   * Sets the frame the clips land in, which is [OutputFrame.Auto] until this is called.
   */
  public fun frame(frame: OutputFrame): CompositionBuilder = apply { composition = composition.withFrame(frame) }

  internal fun build(): Composition =
    composition.withTracks(
      if (primary.isEmpty() && extraTracks.isNotEmpty()) {
        extraTracks.toList()
      } else {
        listOf(Track(primary.toList())) + extraTracks
      },
    )
}

/**
 * Builds one [Track].
 *
 * @param content Which media streams this track contributes.
 */
@FilmstripDsl
public class TrackBuilder internal constructor(
  content: TrackContent,
) {
  private var track = Track(clips = emptyList(), content = content)

  /**
   * Appends a clip reading from [source], configured by [block].
   */
  public fun clip(
    source: MediaSource,
    block: ClipBuilder.() -> Unit = {},
  ): TrackBuilder = clip(clipOf(source, block))

  /**
   * Appends a still image, held for [duration] and configured by [block].
   */
  @ExperimentalFilmstripApi
  public fun image(
    image: ImageSource,
    duration: Duration,
    block: ClipBuilder.() -> Unit = {},
  ): TrackBuilder = clip(MediaSource.Image(image, duration), block)

  /**
   * Appends [color], held for [duration] and configured by [block].
   */
  public fun solid(
    color: ArgbColor,
    duration: Duration,
    block: ClipBuilder.() -> Unit = {},
  ): TrackBuilder = clip(MediaSource.Solid(color, duration), block)

  /**
   * Appends an already-built clip.
   */
  public fun clip(clip: Clip): TrackBuilder = apply { track = track.withClips(track.clips + clip) }

  /**
   * Adds effects that apply to every clip on this track, after each clip's own.
   */
  public fun effects(block: EffectsBuilder.() -> Unit): TrackBuilder = effects(effectsOf(block))

  /**
   * Adds already-built track effects.
   */
  public fun effects(effects: List<EffectSpec>): TrackBuilder =
    apply { track = track.withEffects(track.effects + effects) }

  /**
   * Adds audio effects that run on every clip on this track, after each clip's own, after any already added.
   */
  public fun audioEffects(block: AudioEffectsBuilder.() -> Unit): TrackBuilder = audioEffects(audioEffectsOf(block))

  /**
   * Adds already-built track audio effects.
   */
  public fun audioEffects(audioEffects: List<AudioEffectSpec>): TrackBuilder =
    apply { track = track.withAudioEffects(track.audioEffects + audioEffects) }

  /**
   * Sets what happens to this track's audio before it is mixed.
   */
  public fun audio(level: AudioLevel): TrackBuilder = apply { track = track.withAudio(level) }

  /**
   * Ramps this track's audio up from silence over [duration], starting where the track does.
   *
   * The ramp multiplies whatever [audio] set, an envelope included, so it rises to that level
   * rather than past it and composes with [fadeOut].
   */
  public fun fadeIn(duration: Duration): TrackBuilder = apply { track = track.withFadeIn(duration) }

  /**
   * Ramps this track's audio down to silence over the [duration] before it ends.
   *
   * The ramp multiplies whatever [audio] set, an envelope included, and composes with [fadeIn]. A
   * looping track ends where the composition does, so the ramp lands there.
   */
  public fun fadeOut(duration: Duration): TrackBuilder = apply { track = track.withFadeOut(duration) }

  /**
   * Holds the track off until [start] into the composition.
   */
  public fun start(start: Duration): TrackBuilder = apply { track = track.withStart(start) }

  /**
   * Repeats the track until the longest non-looping one ends.
   *
   * The run of clips is laid down again from the top as many times as it takes, and the last pass is
   * cut where it runs past the end.
   */
  public fun looping(looping: Boolean = true): TrackBuilder = apply { track = track.withLooping(looping) }

  /**
   * Draws this track as a layer at [placement] rather than over the whole frame.
   */
  public fun placement(placement: LayerPlacement): TrackBuilder = apply { track = track.withPlacement(placement) }

  /**
   * Draws this track as a layer inside [rect] at [opacity] rather than over the whole frame.
   *
   * @throws IllegalArgumentException When [rect] has no area inside the frame or [opacity] is outside 0 to 1.
   */
  public fun placement(
    rect: NormalizedRect,
    opacity: Float = 1f,
  ): TrackBuilder = placement(LayerPlacement(rect, opacity))

  internal fun build(): Track = track
}

/**
 * Builds one [Clip].
 */
@FilmstripDsl
public class ClipBuilder internal constructor(
  source: MediaSource,
) {
  private var clip = Clip(source)

  /**
   * Keeps only `[start, endExclusive)` of the source.
   */
  public fun trim(
    start: Duration,
    endExclusive: Duration,
  ): ClipBuilder = trim(TimeRange(start, endExclusive))

  /**
   * Keeps only [range] of the source.
   */
  public fun trim(range: TimeRange): ClipBuilder = apply { clip = clip.withTrim(range) }

  /**
   * Keeps only [range] of the source, written `2.seconds..<8.seconds`.
   *
   * The range is half-open, so the frame at its end is not kept.
   */
  public fun trim(range: OpenEndRange<Duration>): ClipBuilder = trim(TimeRange(range))

  /**
   * Lets the cut move back up to [duration] to reach a sync sample, so a trimmed export can copy
   * its streams rather than re-encode them.
   *
   * Zero, the default, keeps the cut where [trim] put it.
   */
  public fun snapWithin(duration: Duration): ClipBuilder = apply { clip = clip.withSnapWithin(duration) }

  /**
   * Adds effects that apply to this clip only, before any track or composition effect.
   */
  public fun effects(block: EffectsBuilder.() -> Unit): ClipBuilder = effects(effectsOf(block))

  /**
   * Adds already-built clip effects.
   */
  public fun effects(effects: List<EffectSpec>): ClipBuilder = apply { clip = clip.withEffects(clip.effects + effects) }

  /**
   * Adds audio effects that run on this clip's audio only, before its level and fades, after any already added.
   */
  public fun audioEffects(block: AudioEffectsBuilder.() -> Unit): ClipBuilder = audioEffects(audioEffectsOf(block))

  /**
   * Adds already-built clip audio effects.
   */
  public fun audioEffects(audioEffects: List<AudioEffectSpec>): ClipBuilder =
    apply { clip = clip.withAudioEffects(clip.audioEffects + audioEffects) }

  /**
   * Opens this clip through [transition], out of the clip before it or from a colour when it is the first.
   */
  public fun transitionIn(transition: Transition): ClipBuilder = apply { clip = clip.withTransitionIn(transition) }

  /**
   * Opens this clip through a transition of [kind] that plays for [duration].
   */
  public fun transitionIn(
    kind: TransitionKind,
    duration: Duration,
  ): ClipBuilder = transitionIn(Transition(kind, duration))

  /**
   * Ends this clip through [transition], toward a colour. Valid only on the last clip of a track that does not loop.
   */
  public fun transitionOut(transition: Transition): ClipBuilder = apply { clip = clip.withTransitionOut(transition) }

  /**
   * Ends this clip through a transition of [kind] that plays for [duration].
   */
  public fun transitionOut(
    kind: TransitionKind,
    duration: Duration,
  ): ClipBuilder = transitionOut(Transition(kind, duration))

  /**
   * Sets what happens to this clip's audio.
   */
  public fun audio(level: AudioLevel): ClipBuilder = apply { clip = clip.withAudio(level) }

  /**
   * Ramps this clip's audio up from silence over [duration] from its first kept sample.
   *
   * The ramp multiplies whatever [audio] set, an envelope included, so it rises to that level
   * rather than past it and composes with [fadeOut].
   */
  public fun fadeIn(duration: Duration): ClipBuilder = apply { clip = clip.withFadeIn(duration) }

  /**
   * Ramps this clip's audio down to silence over the [duration] before its last kept sample.
   *
   * The ramp multiplies whatever [audio] set, an envelope included. Measured on the composition
   * timeline back from the end of the trim, so retrimming the clip moves the fade with it.
   */
  public fun fadeOut(duration: Duration): ClipBuilder = apply { clip = clip.withFadeOut(duration) }

  /**
   * Plays the trim at one [factor] throughout, where 2.0 runs it in half the time and 0.5 in twice the time.
   *
   * The audio keeps its pitch.
   *
   * @throws IllegalArgumentException when [factor] is outside [CLIP_SPEED_RANGE].
   */
  public fun speed(factor: Double): ClipBuilder = apply { clip = clip.withSpeed(factor) }

  /**
   * Plays the trim at [speed], at one factor or along a ramp.
   *
   * The audio keeps its pitch.
   */
  public fun speed(speed: ClipSpeed): ClipBuilder = apply { clip = clip.withSpeed(speed) }

  /**
   * Plays the source's audio track [id] and leaves its other audio tracks out.
   *
   * Read the id off [dev.jordond.filmstrip.media.MediaInfo.audioTracks]. Left unset, the clip plays the track the
   * container flags as the default. An id the source does not carry is refused when the composition is planned.
   */
  public fun audioTrack(id: AudioTrackId): ClipBuilder = apply { clip = clip.withAudioTrack(id) }

  internal fun build(): Clip = clip
}

/**
 * Collects effect declarations.
 *
 * The order you add effects in does not matter. They are sorted into filmstrip's canonical pipeline
 * order at plan time, so a watermark added before a crop is still drawn after the crop.
 */
@FilmstripDsl
public class EffectsBuilder internal constructor() {
  private val effects = mutableListOf<EffectSpec>()

  /**
   * Adds one effect, built-in or third-party.
   */
  public fun add(effect: EffectSpec): EffectsBuilder = apply { effects += effect }

  /**
   * Adds several effects.
   */
  public fun addAll(effects: List<EffectSpec>): EffectsBuilder = apply { this.effects += effects }

  internal fun build(): List<EffectSpec> = effects.toList()
}

/**
 * Collects audio effect declarations.
 *
 * The order you add effects in is the order they run in.
 */
@FilmstripDsl
public class AudioEffectsBuilder internal constructor() {
  private val effects = mutableListOf<AudioEffectSpec>()

  /**
   * Adds one audio effect.
   */
  public fun add(effect: AudioEffectSpec): AudioEffectsBuilder = apply { effects += effect }

  /**
   * Adds several audio effects.
   */
  public fun addAll(effects: List<AudioEffectSpec>): AudioEffectsBuilder = apply { this.effects += effects }

  internal fun build(): List<AudioEffectSpec> = effects.toList()
}

package dev.jordond.filmstrip.edit

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.audio.AudioEffectSpec
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.internal.unlisted
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.heldFor
import kotlin.time.Duration

/**
 * A complete, immutable description of an edit: what to read, what to cut, what to apply.
 *
 * Output format lives in [dev.jordond.filmstrip.export.ExportSpec], so one composition can be previewed and then
 * exported at several qualities. Pass the same value to `preview()` and to `export()`.
 *
 * Clips live on [Track]s, which play at the same time as each other rather than one after another.
 * Most edits have a single track and never name one. [clips] reads it and the composition builder fills it.
 *
 * @property tracks The layers to render, the first of which is the primary one.
 * @property effects Effects applied to the composited output, after every track's own effects.
 * @property audio What to do with the composition's audio once every track has been mixed.
 * @property fill What fills the frame where no clip's pixels land.
 * @property audioEffects Audio effects run on the finished mix, after every level, in the order given.
 * @property frame The frame the clips land in, before the composition's own geometry effects run on it.
 */
@Immutable
@Poko
public class Composition(
  public val tracks: List<Track>,
  public val effects: List<EffectSpec> = emptyList(),
  public val audio: AudioSpec = AudioSpec.Keep,
  public val fill: Fill = Fill.Black,
  public val audioEffects: List<AudioEffectSpec> = emptyList(),
  public val frame: OutputFrame = OutputFrame.Auto,
) {
  /**
   * The primary track's clips, which for a single-track edit is every clip there is.
   */
  public val clips: List<Clip>
    get() = tracks.firstOrNull()?.clips ?: emptyList()

  /**
   * Total duration after trimming and each clip's speed.
   *
   * The longest non-looping track, since tracks play together. Null while any clip's trim is
   * open-ended, and null when every track loops, which is an edit with nothing to bound it. Probe
   * the sources first if you need a number before then.
   */
  public val duration: Duration?
    get() {
      if (tracks.isEmpty()) return Duration.ZERO
      val timed = tracks.filterNot { it.looping }
      if (timed.isEmpty()) return null
      return timed.fold(Duration.ZERO) { longest, track -> maxOf(longest, track.duration ?: return null) }
    }

  /**
   * A copy whose primary track holds different clips.
   */
  public fun withClips(clips: List<Clip>): Composition {
    val primary = tracks.firstOrNull()?.withClips(clips) ?: Track(clips)
    return copy(tracks = listOf(primary) + tracks.drop(1))
  }

  /**
   * A copy with different tracks.
   */
  public fun withTracks(tracks: List<Track>): Composition = copy(tracks = tracks)

  /**
   * A copy with different composition-level effects.
   */
  public fun withEffects(effects: List<EffectSpec>): Composition = copy(effects = effects)

  /**
   * A copy with a different audio treatment.
   */
  public fun withAudio(audio: AudioSpec): Composition = copy(audio = audio)

  /**
   * A copy with a different fill.
   */
  public fun withFill(fill: Fill): Composition = copy(fill = fill)

  /**
   * A copy with different audio effects on the finished mix.
   */
  public fun withAudioEffects(audioEffects: List<AudioEffectSpec>): Composition = copy(audioEffects = audioEffects)

  /**
   * A copy whose clips land in [frame].
   */
  public fun withFrame(frame: OutputFrame): Composition = copy(frame = frame)

  private fun copy(
    tracks: List<Track> = this.tracks,
    effects: List<EffectSpec> = this.effects,
    audio: AudioSpec = this.audio,
    fill: Fill = this.fill,
    audioEffects: List<AudioEffectSpec> = this.audioEffects,
    frame: OutputFrame = this.frame,
  ): Composition = Composition(tracks, effects, audio, fill, audioEffects, frame)
}

/**
 * One layer of a composition: clips laid end to end, playing alongside the other tracks.
 *
 * Tracks run at the same time. The first track is the primary one, which sets the output frame unless
 * [Composition.frame] says otherwise, and is the only one that may carry video. Every later track is an audio-only
 * bed, like music or a voice over, and its audio is mixed with the rest. A later track that carries video is refused
 * at plan time.
 *
 * Track effects apply to every clip on the track, which is the cheap way to grade a run of clips at
 * once. They are lowered onto each clip individually, so an effect whose result depends on where a
 * frame sits in the track cannot be expressed here. Nothing in the built-in catalogue is like that.
 *
 * @property clips The sources to play, in order.
 * @property content Which media streams this track contributes.
 * @property effects Effects applied to every clip on this track, after each clip's own.
 * @property audio What to do with this track's audio before it is mixed.
 * @property start Where in the composition this track begins. The track is silent before it, and the primary track
 * shows the composition's [Composition.fill] there. Zero or later.
 * @property looping Whether the track repeats until the longest non-looping track ends. The run of
 * clips is laid down again from the top as many times as it takes, and the last pass is cut where
 * it runs past the end. A composition needs at least one non-looping track to have a duration at
 * all.
 * @property fadeIn How long the audio takes to rise from silence, starting where the track does.
 * It multiplies [audio] rather than replacing it, so a fade over a level or an envelope reaches
 * what that asked for. Zero or longer.
 * @property fadeOut How long the audio takes to fall to silence before the track ends, which for a
 * [looping] track is where the composition ends. Zero or longer.
 * @property audioEffects Audio effects run on every clip of this track, after each clip's own and before its level,
 * in the order given.
 * @throws IllegalArgumentException when [start], [fadeIn] or [fadeOut] is negative.
 */
@Poko
public class Track(
  public val clips: List<Clip>,
  public val content: TrackContent = TrackContent.AudioAndVideo,
  public val effects: List<EffectSpec> = emptyList(),
  public val audio: AudioLevel = AudioLevel.Inherit,
  public val start: Duration = Duration.ZERO,
  public val looping: Boolean = false,
  public val fadeIn: Duration = Duration.ZERO,
  public val fadeOut: Duration = Duration.ZERO,
  public val audioEffects: List<AudioEffectSpec> = emptyList(),
) {
  init {
    require(start >= Duration.ZERO) { "A track starts at zero or later, got $start." }
    requireFades(fadeIn, fadeOut)
  }

  /**
   * How long this track runs, counting from the start of the composition.
   *
   * Null while any clip is untrimmed or open-ended and its source has not been probed. Meaningless
   * for a [looping] track, which ends when the rest of the composition does.
   */
  public val duration: Duration?
    get() = clips.fold(start) { total, clip -> total + (clip.duration ?: return null) }

  /**
   * A copy with different clips.
   */
  public fun withClips(clips: List<Clip>): Track = copy(clips = clips)

  /**
   * A copy that contributes different streams.
   */
  public fun withContent(content: TrackContent): Track = copy(content = content)

  /**
   * A copy with different track-level effects.
   */
  public fun withEffects(effects: List<EffectSpec>): Track = copy(effects = effects)

  /**
   * A copy at a different audio level.
   */
  public fun withAudio(audio: AudioLevel): Track = copy(audio = audio)

  /**
   * A copy that begins at a different point in the composition.
   */
  public fun withStart(start: Duration): Track = copy(start = start)

  /**
   * A copy that loops, or plays its clips once.
   */
  public fun withLooping(looping: Boolean): Track = copy(looping = looping)

  /**
   * A copy whose audio rises from silence over [fadeIn].
   */
  public fun withFadeIn(fadeIn: Duration): Track = copy(fadeIn = fadeIn)

  /**
   * A copy whose audio falls to silence over [fadeOut].
   */
  public fun withFadeOut(fadeOut: Duration): Track = copy(fadeOut = fadeOut)

  /**
   * A copy with different track-level audio effects.
   */
  public fun withAudioEffects(audioEffects: List<AudioEffectSpec>): Track = copy(audioEffects = audioEffects)

  private fun copy(
    clips: List<Clip> = this.clips,
    content: TrackContent = this.content,
    effects: List<EffectSpec> = this.effects,
    audio: AudioLevel = this.audio,
    start: Duration = this.start,
    looping: Boolean = this.looping,
    fadeIn: Duration = this.fadeIn,
    fadeOut: Duration = this.fadeOut,
    audioEffects: List<AudioEffectSpec> = this.audioEffects,
  ): Track = Track(clips, content, effects, audio, start, looping, fadeIn, fadeOut, audioEffects)
}

/**
 * Which media streams a track contributes to the output.
 *
 * A music bed is [Audio], and anything read straight from a camera roll is [AudioAndVideo]. Only the primary track
 * may carry video, so a later track set to [Video] or [AudioAndVideo] is refused at plan time. Selecting one here
 * drops the other before mixing, rather than muting it.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface TrackContent {
  /**
   * Audio only. Video from these clips is never decoded.
   */
  public data object Audio : TrackContent

  /**
   * Video only. Audio from these clips is never decoded.
   */
  public data object Video : TrackContent

  /**
   * Both, which is what a plain video clip contributes.
   */
  public data object AudioAndVideo : TrackContent

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [TrackContent]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public data object Unlisted : TrackContent

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<TrackContent> = listOf(Audio, Video, AudioAndVideo)
  }
}

/**
 * Whether a track with this content contributes its audio to the output.
 *
 * Planner and backends read this rather than comparing against a member, so a new kind does not build until it says
 * what it carries.
 */
@InternalFilmstripApi
public val TrackContent.carriesAudio: Boolean
  get() =
    when (this) {
      TrackContent.Audio -> true
      TrackContent.Video -> false
      TrackContent.AudioAndVideo -> true
      TrackContent.Unlisted -> unlisted()
    }

/**
 * Whether a track with this content contributes its video to the output.
 *
 * Planner and backends read this rather than comparing against a member, so a new kind does not build until it says
 * what it carries.
 */
@InternalFilmstripApi
public val TrackContent.carriesVideo: Boolean
  get() =
    when (this) {
      TrackContent.Audio -> false
      TrackContent.Video -> true
      TrackContent.AudioAndVideo -> true
      TrackContent.Unlisted -> unlisted()
    }

/**
 * One source contributing a time range to a track.
 *
 * Clip effects run before track effects, which run before composition effects. All three are sorted
 * into filmstrip's canonical pipeline order, so the order you write them in does not matter, but
 * the scope you write them in does.
 *
 * @property source Where to read the media from.
 * @property trim The part of the source to keep, or null for all of it.
 * @property effects Effects applied to this clip only.
 * @property audio What to do with this clip's audio.
 * @property snapWithin How far back the cut may move to reach a sync sample, which is what lets a
 *   trimmed export copy its streams instead of re-encoding them. Zero, the default, keeps the cut
 *   where it was asked for. A cut that already lands on a sync sample copies at any value, this one
 *   included, since reaching it costs no accuracy.
 * @property fadeIn How long the audio takes to rise from silence, starting at the first kept
 *   sample. It multiplies [audio] rather than replacing it, so a fade over a level or an envelope
 *   reaches what that asked for. Measured on the composition timeline, so [speed] does not stretch it. Zero or
 *   longer.
 * @property fadeOut How long the audio takes to fall to silence before the last kept sample.
 *   Measured on the composition timeline back from the end of [trim], so retrimming the clip moves
 *   the fade with it and [speed] does not stretch it. Zero or longer.
 * @property speed How fast [trim] plays, where 2.0 runs it in half the time and 0.5 in twice the time, always keeping
 * the audio's pitch. [trim] stays in source time and everything else on this clip, the effects, overlays, fades and
 * envelopes, is in composition time. Inside [CLIP_SPEED_RANGE]. A still shows the same pixels at any speed, so its
 * length ignores this.
 * @property audioTrack Which of the source's audio tracks this clip plays, read off [MediaInfo.audioTracks], or null
 * for the one the container flags as the default, which is [MediaInfo.audio]. Every other audio track of the source is
 * left out, on a copy as well. An id the source does not carry is refused with
 * [dev.jordond.filmstrip.FilmstripError.InvalidComposition] when the composition is planned.
 * @property audioEffects Audio effects run on this clip's audio after its [speed] and before its level and fades, in
 * the order given.
 * @throws IllegalArgumentException when [speed] is outside [CLIP_SPEED_RANGE], or [fadeIn] or [fadeOut] is negative.
 */
@Poko
public class Clip(
  public val source: MediaSource,
  public val trim: TimeRange? = null,
  public val effects: List<EffectSpec> = emptyList(),
  public val audio: AudioLevel = AudioLevel.Inherit,
  public val snapWithin: Duration = Duration.ZERO,
  public val fadeIn: Duration = Duration.ZERO,
  public val fadeOut: Duration = Duration.ZERO,
  public val speed: Double = 1.0,
  public val audioTrack: AudioTrackId? = null,
  public val audioEffects: List<AudioEffectSpec> = emptyList(),
) {
  init {
    require(isValidClipSpeed(speed)) {
      "A clip's speed is from ${CLIP_SPEED_RANGE.start} to ${CLIP_SPEED_RANGE.endInclusive}, got $speed."
    }
    requireFades(fadeIn, fadeOut)
  }

  /**
   * How long this clip runs on the composition timeline, or null while it is untrimmed or open-ended
   * and the source has not been probed.
   *
   * A still needs no probe, because its source already says how long it is held, so even an
   * open-ended trim over one resolves to the length a backend lays.
   */
  public val duration: Duration?
    get() =
      source.heldFor?.let { stillHold(it, trim) }
        ?: trim?.duration?.let { outputLengthOf(it, speed) }

  /**
   * A copy that reads from [source], keeping the trim and everything else as it was.
   */
  public fun withSource(source: MediaSource): Clip = copy(source = source)

  /**
   * A copy trimmed to [trim], or untrimmed when null.
   */
  public fun withTrim(trim: TimeRange?): Clip = copy(trim = trim)

  /**
   * A copy with different clip-level effects.
   */
  public fun withEffects(effects: List<EffectSpec>): Clip = copy(effects = effects)

  /**
   * A copy at a different audio level.
   */
  public fun withAudio(audio: AudioLevel): Clip = copy(audio = audio)

  /**
   * A copy that lets the cut move back up to [snapWithin] to reach a sync sample.
   */
  public fun withSnapWithin(snapWithin: Duration): Clip = copy(snapWithin = snapWithin)

  /**
   * A copy whose audio rises from silence over [fadeIn].
   */
  public fun withFadeIn(fadeIn: Duration): Clip = copy(fadeIn = fadeIn)

  /**
   * A copy whose audio falls to silence over [fadeOut].
   */
  public fun withFadeOut(fadeOut: Duration): Clip = copy(fadeOut = fadeOut)

  /**
   * A copy that plays its trim at [speed].
   */
  public fun withSpeed(speed: Double): Clip = copy(speed = speed)

  /**
   * A copy that plays the source's audio track [audioTrack], or its default track when null.
   */
  public fun withAudioTrack(audioTrack: AudioTrackId?): Clip = copy(audioTrack = audioTrack)

  /**
   * A copy with different clip-level audio effects.
   */
  public fun withAudioEffects(audioEffects: List<AudioEffectSpec>): Clip = copy(audioEffects = audioEffects)

  private fun copy(
    source: MediaSource = this.source,
    trim: TimeRange? = this.trim,
    effects: List<EffectSpec> = this.effects,
    audio: AudioLevel = this.audio,
    snapWithin: Duration = this.snapWithin,
    fadeIn: Duration = this.fadeIn,
    fadeOut: Duration = this.fadeOut,
    speed: Double = this.speed,
    audioTrack: AudioTrackId? = this.audioTrack,
    audioEffects: List<AudioEffectSpec> = this.audioEffects,
  ): Clip = Clip(source, trim, effects, audio, snapWithin, fadeIn, fadeOut, speed, audioTrack, audioEffects)
}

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

private fun requireFades(
  fadeIn: Duration,
  fadeOut: Duration,
) {
  require(fadeIn >= Duration.ZERO && fadeOut >= Duration.ZERO) {
    "A fade lasts zero or longer, got $fadeIn in and $fadeOut out."
  }
}

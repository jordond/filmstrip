package dev.jordond.filmstrip.edit

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.audio.AudioEffectSpec
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.geometry.Fill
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
 * @property tracks The tracks to render, painted in list order. The first is the primary one at the bottom, and each
 * later track that carries a picture is a layer drawn over the ones before it.
 * @property effects Effects applied after every track's own effects. Geometry shapes the primary track and the output
 * frame and never reaches a layer. Colour and other effects that run under [fill] run on the primary and on each layer
 * alone before the layers are mixed, and effects that run over the fill run on the finished picture.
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
 * One run of clips laid end to end, playing alongside the other tracks.
 *
 * Tracks run at the same time and paint in list order. The first track is the primary one at the bottom, which sets
 * the output frame unless [Composition.frame] says otherwise and takes no [placement]. A later track whose clips have
 * a picture is a layer drawn over the tracks before it, into its [placement] or over the whole frame without one. It
 * shows only while one of its clips with a picture plays and never holds a frame past its end. A later track of
 * audio-only sources, like music or a voice over, is a bed. Every track's audio is mixed with the rest.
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
 * @property placement Where a layer draws and at what opacity, or null to cover the whole frame. A placement on the
 * primary track is refused at plan time.
 * @throws IllegalArgumentException when [start], [fadeIn] or [fadeOut] is negative.
 */
@Immutable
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
  public val placement: LayerPlacement? = null,
) {
  init {
    require(start >= Duration.ZERO) { "A track starts at zero or later, got $start." }
    requireFades(fadeIn, fadeOut)
  }

  /**
   * How long this track runs, counting from the start of the composition.
   *
   * A clip with a transition into it opens earlier by that transition's [Transition.overlap], so the track is that
   * much shorter than the clips laid end to end. A dissolve, a wipe, a slide and a push overlap by their whole
   * duration and a fade through a colour by none. A clip's `transitionOut` never changes it. Null while any clip is
   * untrimmed or open-ended and its source has not been probed. Meaningless for a [looping] track, which ends when the
   * rest of the composition does.
   */
  public val duration: Duration?
    get() {
      val lengths = clipLengths() ?: return null
      if (lengths.isEmpty()) return start
      val overlaps = overlapsOf(clips.map { it.transitionIn }, looping = false)
      val offsets = clipOffsetsOf(lengths, overlaps)
      return start + offsets.last() + lengths.last()
    }

  /**
   * Where each clip sits on the composition timeline, one entry per clip of [clips].
   *
   * The first clip opens at [start] and each later one where the one before it ends, less the [Transition.overlap]
   * of the transition into it. A clip keeps its whole length. Null while any clip is untrimmed or open-ended and its
   * source has not been probed.
   */
  public val clipSpans: List<TimeRange>?
    get() {
      val lengths = clipLengths() ?: return null
      val overlaps = overlapsOf(clips.map { it.transitionIn }, looping = false)
      return clipOffsetsOf(lengths, overlaps).mapIndexed { index, offset ->
        TimeRange(start + offset, start + offset + lengths[index])
      }
    }

  private fun clipLengths(): List<Duration>? = clips.map { it.duration ?: return null }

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

  /**
   * A copy drawn at a different placement, or over the whole frame for null.
   */
  public fun withPlacement(placement: LayerPlacement?): Track = copy(placement = placement)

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
    placement: LayerPlacement? = this.placement,
  ): Track = Track(clips, content, effects, audio, start, looping, fadeIn, fadeOut, audioEffects, placement)
}

/**
 * Which media streams a track contributes to the output.
 *
 * A music bed is [Audio], and anything read straight from a camera roll is [AudioAndVideo]. A later track whose
 * content has video and whose clips have a picture is a layer, so a layer that should add no sound says [Video].
 * Selecting one here drops the other before mixing, rather than muting it.
 */
public enum class TrackContent {
  /**
   * Audio only. Video from these clips is never decoded.
   */
  Audio,

  /**
   * Video only. Audio from these clips is never decoded.
   */
  Video,

  /**
   * Both, which is what a plain video clip contributes.
   */
  AudioAndVideo,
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
 * @property speed How fast [trim] plays, at one factor or along a ramp, where 2.0 runs it in half the time and 0.5 in
 * twice the time, always keeping the audio's pitch. [trim] and a ramp's points stay in source time and everything else
 * on this clip, the effects, overlays, fades and envelopes, is in composition time. A still shows the same pixels at
 * any speed, so its length ignores this.
 * @property audioTrack Which of the source's audio tracks this clip plays, read off [MediaInfo.audioTracks], or null
 * for the one the container flags as the default, which is [MediaInfo.audio]. Every other audio track of the source is
 * left out, on a copy as well. An id the source does not carry is refused with
 * [dev.jordond.filmstrip.FilmstripError.InvalidComposition] when the composition is planned.
 * @property audioEffects Audio effects run on this clip's audio after its [speed] and before its level and fades, in
 * the order given.
 * @property transitionIn How this clip opens out of the clip before it, or from a colour when it is the first. It
 * makes the clip open earlier by its [Transition.overlap], the whole duration for a dissolve, a wipe, a slide and a
 * push. Null opens it with a cut.
 * @property transitionOut How the last clip of a track gives way to a colour at its end, or null for a cut. It never
 * moves a clip or changes a duration, and is valid only on a clip no other clip follows.
 * @throws IllegalArgumentException when [fadeIn] or [fadeOut] is negative.
 */
@Immutable
@Poko
public class Clip(
  public val source: MediaSource,
  public val trim: TimeRange? = null,
  public val effects: List<EffectSpec> = emptyList(),
  public val audio: AudioLevel = AudioLevel.Inherit,
  public val snapWithin: Duration = Duration.ZERO,
  public val fadeIn: Duration = Duration.ZERO,
  public val fadeOut: Duration = Duration.ZERO,
  public val speed: ClipSpeed = ClipSpeed.Normal,
  public val audioTrack: AudioTrackId? = null,
  public val audioEffects: List<AudioEffectSpec> = emptyList(),
  public val transitionIn: Transition? = null,
  public val transitionOut: Transition? = null,
) {
  init {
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
        ?: trim?.let { range -> range.endExclusive?.let { outputLengthOf(range.start, it, speed) } }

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
  public fun withSpeed(speed: ClipSpeed): Clip = copy(speed = speed)

  /**
   * A copy that plays its trim at one [factor] throughout.
   *
   * @throws IllegalArgumentException when [factor] is outside [CLIP_SPEED_RANGE].
   */
  public fun withSpeed(factor: Double): Clip = copy(speed = ClipSpeed.Constant(factor))

  /**
   * A copy that plays the source's audio track [audioTrack], or its default track when null.
   */
  public fun withAudioTrack(audioTrack: AudioTrackId?): Clip = copy(audioTrack = audioTrack)

  /**
   * A copy with different clip-level audio effects.
   */
  public fun withAudioEffects(audioEffects: List<AudioEffectSpec>): Clip = copy(audioEffects = audioEffects)

  /**
   * A copy that opens through [transitionIn], or with a cut when null.
   */
  public fun withTransitionIn(transitionIn: Transition?): Clip = copy(transitionIn = transitionIn)

  /**
   * A copy that ends through [transitionOut], or with a cut when null.
   */
  public fun withTransitionOut(transitionOut: Transition?): Clip = copy(transitionOut = transitionOut)

  private fun copy(
    source: MediaSource = this.source,
    trim: TimeRange? = this.trim,
    effects: List<EffectSpec> = this.effects,
    audio: AudioLevel = this.audio,
    snapWithin: Duration = this.snapWithin,
    fadeIn: Duration = this.fadeIn,
    fadeOut: Duration = this.fadeOut,
    speed: ClipSpeed = this.speed,
    audioTrack: AudioTrackId? = this.audioTrack,
    audioEffects: List<AudioEffectSpec> = this.audioEffects,
    transitionIn: Transition? = this.transitionIn,
    transitionOut: Transition? = this.transitionOut,
  ): Clip =
    Clip(
      source,
      trim,
      effects,
      audio,
      snapWithin,
      fadeIn,
      fadeOut,
      speed,
      audioTrack,
      audioEffects,
      transitionIn,
      transitionOut,
    )
}

private fun requireFades(
  fadeIn: Duration,
  fadeOut: Duration,
) {
  require(fadeIn >= Duration.ZERO && fadeOut >= Duration.ZERO) {
    "A fade lasts zero or longer, got $fadeIn in and $fadeOut out."
  }
}

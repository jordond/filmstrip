package dev.jordond.filmstrip.export

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition

/**
 * One reason an export re-encodes rather than copying its streams across.
 *
 * A copy is near-instant and lossless, so an export that misses it is worth explaining. Every
 * member names one thing the caller can drop to get the copy back, and [ExportPlan.copyBlockedBy]
 * lists the ones that applied.
 *
 * None of these is an [Adjustment]: the caller asked for an output and got exactly that output, so
 * nothing was changed behind their back and [ExportSpec.strict] has nothing to refuse.
 */
public enum class CopyBlocker {
  /**
   * More than one track, whose audio has to be mixed.
   */
  MultipleTracks,

  /**
   * More than one clip, which has to be joined.
   */
  MultipleClips,

  /**
   * Composition-level effects, which have to be rendered.
   */
  CompositionHasEffects,

  /**
   * Track-level effects, which have to be rendered.
   */
  TrackHasEffects,

  /**
   * Clip-level effects, which have to be rendered.
   */
  ClipHasEffects,

  /**
   * Audio effects on the composition, which have to run on decoded samples.
   */
  CompositionHasAudioEffects,

  /**
   * Audio effects on the track, which have to run on decoded samples.
   */
  TrackHasAudioEffects,

  /**
   * Audio effects on the clip, which have to run on decoded samples.
   */
  ClipHasAudioEffects,

  /**
   * [ExportSpec.frameRate] names a rate, which only an encoder can deliver.
   */
  FrameRateSet,

  /**
   * [ExportSpec.videoCodec] names a codec rather than leaving it to the source's own. Neither
   * [VideoCodec.Auto] nor [VideoCodec.MatchSource] blocks a copy.
   */
  VideoCodecNamed,

  /**
   * [ExportSpec.audioCodec] names a codec rather than leaving it to the source's own.
   */
  AudioCodecNamed,

  /**
   * [ExportSpec.heightPx] names a height below the source's own, which only an encoder can deliver.
   * A height at or above it keeps the source's frame and blocks nothing.
   */
  HeightSet,

  /**
   * [ExportSpec.videoRate] is something other than [VideoRate.Auto], a fixed rate or a quality tier, or
   * [ExportSpec.audioBitrate] is set. Only an encoder can deliver either.
   */
  BitrateSet,

  /**
   * Geometry moves the frame away from the source's, whether from a target height or an effect.
   */
  FrameResized,

  /**
   * [Composition.audio] leaves a stream the source carries out of the file, the way
   * [dev.jordond.filmstrip.edit.AudioSpec.Remove] and [dev.jordond.filmstrip.edit.AudioSpec.AudioOnly] do.
   */
  AudioSpecChanged,

  /**
   * The track is held off until after the composition starts, so the output opens on a gap.
   */
  TrackStartsLate,

  /**
   * The track contributes only audio or only video, so a stream the source carries is dropped.
   */
  TrackDropsAStream,

  /**
   * The clip's audio level is not unity, so the samples have to be scaled.
   */
  ClipGainChanged,

  /**
   * The track's audio level is not unity, so the samples have to be scaled.
   */
  TrackGainChanged,

  /**
   * The composition's audio level is not unity, so the samples have to be scaled. That is
   * [dev.jordond.filmstrip.edit.AudioSpec.Mute], or a volume other than one.
   */
  CompositionGainChanged,

  /**
   * The clip's speed is not one, so its frames have to be retimed and its audio stretched.
   */
  ClipSpeedChanged,

  /**
   * The clip opens or ends through a transition, so its frames have to be mixed with a colour.
   */
  ClipHasTransition,

  /**
   * The clip is trimmed and no sync sample sits within [Clip.snapWithin] of the cut, so reaching it
   * means decoding.
   */
  TrimNotOnSyncSample,

  /**
   * The clip ends before its source does and the source's video packets carry no presentation times, the way an AVI
   * with B-frames lists them, so a copy has no frame it knows to stop on. Running the clip to the source's end keeps
   * the copy.
   */
  SourceUntimed,

  /**
   * The muxer, or the container the spec asks for, will not take this source's streams without re-encoding them.
   */
  MuxerRefusesSource,

  /**
   * The source's pixels are not square and the backend cannot copy such a source as it is. On Android, media3's
   * Transformer re-encodes it to square pixels or writes it across unchecked, so a copy never runs there.
   */
  NonSquarePixels,

  /**
   * The source's codecs have no [VideoCodec] or [AudioCodec] member to name them by, so a copy
   * could not report what it wrote.
   */
  SourceCodecUnnameable,

  /**
   * This backend has no stream copy at all.
   */
  BackendCannotCopy,

  /**
   * The grade has to come down to SDR, which only a decode and re-encode can do.
   */
  GradeMustToneMap,
}

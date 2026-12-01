package dev.jordond.filmstrip.export

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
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
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface CopyBlocker {
  /**
   * More than one track, whose audio has to be mixed.
   */
  public data object MultipleTracks : CopyBlocker

  /**
   * More than one clip, which has to be joined.
   */
  public data object MultipleClips : CopyBlocker

  /**
   * Composition-level effects, which have to be rendered.
   */
  public data object CompositionHasEffects : CopyBlocker

  /**
   * Track-level effects, which have to be rendered.
   */
  public data object TrackHasEffects : CopyBlocker

  /**
   * Clip-level effects, which have to be rendered.
   */
  public data object ClipHasEffects : CopyBlocker

  /**
   * Audio effects on the composition, which have to run on decoded samples.
   */
  public data object CompositionHasAudioEffects : CopyBlocker

  /**
   * Audio effects on the track, which have to run on decoded samples.
   */
  public data object TrackHasAudioEffects : CopyBlocker

  /**
   * Audio effects on the clip, which have to run on decoded samples.
   */
  public data object ClipHasAudioEffects : CopyBlocker

  /**
   * [ExportSpec.frameRate] names a rate, which only an encoder can deliver.
   */
  public data object FrameRateSet : CopyBlocker

  /**
   * [ExportSpec.videoCodec] names a codec rather than leaving it to the source's own. Neither
   * [VideoCodec.Auto] nor [VideoCodec.MatchSource] blocks a copy.
   */
  public data object VideoCodecNamed : CopyBlocker

  /**
   * [ExportSpec.audioCodec] names a codec rather than leaving it to the source's own.
   */
  public data object AudioCodecNamed : CopyBlocker

  /**
   * [ExportSpec.heightPx] names a height below the source's own, which only an encoder can deliver.
   * A height at or above it keeps the source's frame and blocks nothing.
   */
  public data object HeightSet : CopyBlocker

  /**
   * [ExportSpec.bitrate] names a rate or [ExportSpec.quality] names a tier, which only an encoder can
   * deliver.
   */
  public data object BitrateSet : CopyBlocker

  /**
   * Geometry moves the frame away from the source's, whether from a target height or an effect.
   */
  public data object FrameResized : CopyBlocker

  /**
   * [Composition.audio] leaves a stream the source carries out of the file, the way
   * [dev.jordond.filmstrip.edit.AudioSpec.Remove] and [dev.jordond.filmstrip.edit.AudioSpec.AudioOnly] do.
   */
  public data object AudioSpecChanged : CopyBlocker

  /**
   * The track is held off until after the composition starts, so the output opens on a gap.
   */
  public data object TrackStartsLate : CopyBlocker

  /**
   * The track contributes only audio or only video, so a stream the source carries is dropped.
   */
  public data object TrackDropsAStream : CopyBlocker

  /**
   * The clip's audio level is not unity, so the samples have to be scaled.
   */
  public data object ClipGainChanged : CopyBlocker

  /**
   * The track's audio level is not unity, so the samples have to be scaled.
   */
  public data object TrackGainChanged : CopyBlocker

  /**
   * The composition's audio level is not unity, so the samples have to be scaled. That is
   * [dev.jordond.filmstrip.edit.AudioSpec.Mute], or a volume other than one.
   */
  public data object CompositionGainChanged : CopyBlocker

  /**
   * The clip's speed is not one, so its frames have to be retimed and its audio stretched.
   */
  public data object ClipSpeedChanged : CopyBlocker

  /**
   * The clip is trimmed and no sync sample sits within [Clip.snapWithin] of the cut, so reaching it
   * means decoding.
   */
  public data object TrimNotOnSyncSample : CopyBlocker

  /**
   * The clip ends before its source does and the source's video packets carry no presentation times, the way an AVI
   * with B-frames lists them, so a copy has no frame it knows to stop on. Running the clip to the source's end keeps
   * the copy.
   */
  public data object SourceUntimed : CopyBlocker

  /**
   * The muxer will not take this source's streams without re-encoding them.
   */
  public data object MuxerRefusesSource : CopyBlocker

  /**
   * The source's pixels are not square and the backend cannot copy such a source as it is. On Android, media3's
   * Transformer re-encodes it to square pixels or writes it across unchecked, so a copy never runs there.
   */
  public data object NonSquarePixels : CopyBlocker

  /**
   * The source's codecs have no [VideoCodec] or [AudioCodec] member to name them by, so a copy
   * could not report what it wrote.
   */
  public data object SourceCodecUnnameable : CopyBlocker

  /**
   * This backend has no stream copy at all.
   */
  public data object BackendCannotCopy : CopyBlocker

  /**
   * The grade has to come down to SDR, which only a decode and re-encode can do.
   */
  public data object GradeMustToneMap : CopyBlocker

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [CopyBlocker]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public data object Unlisted : CopyBlocker

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<CopyBlocker> =
      listOf(
        MultipleTracks,
        MultipleClips,
        CompositionHasEffects,
        TrackHasEffects,
        ClipHasEffects,
        CompositionHasAudioEffects,
        TrackHasAudioEffects,
        ClipHasAudioEffects,
        FrameRateSet,
        VideoCodecNamed,
        AudioCodecNamed,
        HeightSet,
        BitrateSet,
        FrameResized,
        AudioSpecChanged,
        TrackStartsLate,
        TrackDropsAStream,
        ClipGainChanged,
        TrackGainChanged,
        CompositionGainChanged,
        ClipSpeedChanged,
        TrimNotOnSyncSample,
        SourceUntimed,
        MuxerRefusesSource,
        NonSquarePixels,
        SourceCodecUnnameable,
        BackendCannotCopy,
        GradeMustToneMap,
      )
  }
}

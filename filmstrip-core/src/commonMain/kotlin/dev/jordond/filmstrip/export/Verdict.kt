package dev.jordond.filmstrip.export

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.capability.ParityNote
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.geometry.Size
import kotlin.time.Duration

/**
 * What this device will do with an edit, decided before any decoding, encoding or writing happens.
 *
 * Returned by [dev.jordond.filmstrip.Filmstrip.plan], and the only source of an [ExportPlan].
 *
 * The set is closed, so a `when` over it needs no `else`.
 */
public sealed interface Verdict {
  /**
   * A verdict with a plan to export, either [Capable] or [Degraded].
   *
   * The set is closed, so a `when` over it needs no `else`.
   *
   * @property plan What will run.
   */
  public sealed interface Runnable : Verdict {
    public val plan: ExportPlan
  }

  /**
   * The edit runs exactly as declared.
   *
   * @property plan What will run.
   */
  @Poko
  public class Capable(
    override val plan: ExportPlan,
  ) : Runnable

  /**
   * The edit runs, but not exactly as declared.
   *
   * Only filmstrip builds one. A test makes its own with `testDegradedVerdict` from `filmstrip-testing`.
   *
   * @property plan What will run, after every fallback.
   * @property adjustments What filmstrip changed to get there. Never empty.
   * @throws IllegalArgumentException when [adjustments] is empty.
   */
  @Poko
  public class Degraded
    @InternalFilmstripApi
    constructor(
      override val plan: ExportPlan,
      public val adjustments: List<Adjustment>,
    ) : Runnable {
      init {
        require(adjustments.isNotEmpty()) { "A degraded verdict needs at least one adjustment." }
      }
    }

  /**
   * The edit cannot run on this device. There is no plan.
   *
   * Only filmstrip builds one. A test makes its own with `testIncapableVerdict` from `filmstrip-testing`.
   *
   * @property reasons Why it cannot run.
   * @property withoutUnsupported What would run with the impossible effects removed, or null when
   *   nothing would or an effect's resolution failed. Its adjustments name each removed effect as
   *   [AdjustmentKind.EffectDropped], alongside anything else the smaller edit changed.
   */
  @Poko
  public class Incapable
    @InternalFilmstripApi
    constructor(
      public val reasons: List<FilmstripError>,
      public val withoutUnsupported: Degraded?,
    ) : Verdict
}

/**
 * One thing filmstrip changed to make the export possible. Ordered as applied.
 *
 * Only filmstrip builds one. A test makes its own with `testAdjustment` from `filmstrip-testing`.
 *
 * @property kind What sort of change this is.
 * @property requested What was asked for, human-readable.
 * @property resolved What will actually happen.
 * @property message A human-readable description of the change.
 */
@Poko
public class Adjustment
  @InternalFilmstripApi
  constructor(
    public val kind: AdjustmentKind,
    public val requested: String,
    public val resolved: String,
    public val message: String,
  )

/**
 * What kind of change an [Adjustment] describes.
 *
 * Not every kind needs to reach the user. [HdrToneMapped] and [EffectDropped] change how the output looks next to the
 * preview the user just watched, [AudioDropped] takes away audio the composition has, and [ColorSpaceChanged] can
 * change it on a color-managed player, so surface those.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface AdjustmentKind {
  /**
   * The requested codec was unavailable and a different one was chosen.
   */
  public data object CodecFallback : AdjustmentKind

  /**
   * Above the encoder's maximum, or odd dimensions rounded to even.
   */
  public data object ResolutionClamped : AdjustmentKind

  /**
   * Above the encoder's bitrate ceiling.
   */
  public data object BitrateClamped : AdjustmentKind

  /**
   * Above what the encoder accepts, or above the source's own rate.
   */
  public data object FrameRateClamped : AdjustmentKind

  /**
   * A grade could not be kept, so it was brought down to SDR.
   *
   * Either the encoder cannot write HDR, or the sources carry transfers that disagree and no one
   * grade describes the output. Asking for [HdrMode.ToneMapToSdr] reports nothing here, since that
   * got what it asked for.
   */
  public data object HdrToneMapped : AdjustmentKind

  /**
   * A resolver returned a degraded realisation of an effect.
   */
  public data object EffectApproximated : AdjustmentKind

  /**
   * An effect was removed because this device cannot run it.
   *
   * Only carried by [Verdict.Incapable.withoutUnsupported], and by the [ExportStatus.Success] of an
   * export that ran its plan.
   */
  public data object EffectDropped : AdjustmentKind

  /**
   * The composition has audio to hear and the output is written without it.
   *
   * Either the device encodes no audio at all, or the output's container carries none of the codecs the device
   * encodes. A composition with nothing to hear, such as one muted with [dev.jordond.filmstrip.edit.AudioSpec.Mute]
   * or with every clip at [dev.jordond.filmstrip.edit.AudioLevel.Mute], reports nothing here, and neither does a spec
   * asking for [AudioCodec.None].
   */
  public data object AudioDropped : AdjustmentKind

  /**
   * A hardware path was unavailable and a slower one was substituted.
   */
  public data object SoftwareFallback : AdjustmentKind

  /**
   * The file records a different color space than was asked for, because the encoder was measured converting into
   * that one when asked for the requested one.
   *
   * The colors decode as authored through the recorded matrix. A color-managed player can still show them a shade
   * apart where the recorded primaries differ from the requested ones.
   */
  public data object ColorSpaceChanged : AdjustmentKind

  /**
   * Key frames a player can start decoding from sit further apart than [ExportSpec.keyFrameInterval] asked, because
   * the encoder places them no closer than a spacing of its own.
   *
   * Every frame still decodes and plays. A seek lands on the frame asked for, though a player may decode from further
   * back to reach it, and a cut copied from the file can only start on one of those key frames.
   */
  public data object KeyFrameIntervalClamped : AdjustmentKind

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [AdjustmentKind]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public data object Unlisted : AdjustmentKind

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<AdjustmentKind> =
      listOf(
        CodecFallback,
        ResolutionClamped,
        BitrateClamped,
        FrameRateClamped,
        HdrToneMapped,
        EffectApproximated,
        EffectDropped,
        AudioDropped,
        SoftwareFallback,
        ColorSpaceChanged,
        KeyFrameIntervalClamped,
      )
  }
}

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

/**
 * What an export will actually do, resolved before it starts.
 *
 * Obtainable only from [Verdict.Capable], [Verdict.Degraded], or the
 * [Verdict.Incapable.withoutUnsupported] fallback of an edit carrying effects this device cannot run.
 *
 * Only filmstrip builds one. A test makes its own with `testExportPlan` from `filmstrip-testing`.
 *
 * @property path Whether the export copies streams, re-encodes only what the trim needs, or
 *   transcodes in full.
 * @property output The resolved output format, after every fallback.
 * @property effectOrder Effects in the exact order they will run, after staging.
 * @property estimate What the export is expected to cost.
 * @property parity The weakest [EffectParity] across [effectOrder]. [EffectParity.Exact] only when
 *   every effect is.
 * @property duration How long the file this export writes will run. A cut that moved back to a sync
 *   sample opens earlier than it was asked to, so this is measured from where each clip resolved to
 *   open rather than from where its trim was written. An [ExportPath.Copy] export writes the frames
 *   on every output slot of this length and stops there, unless the frame on its last slot decodes
 *   after references presented later. Those references are written too, so the file can run past
 *   this by up to the source's reorder depth, which is two frames on a stream with two B-frames. A
 *   copy's audio runs to the end of its trim.
 * @property copyBlockedBy Why this export re-encodes rather than copying its streams across. Empty
 *   when [path] is [ExportPath.Copy], and otherwise every term that applied, so a caller can
 *   see which field to drop to get the near-instant path back.
 * @property inertNotices Every part of the edit that renders nothing and so was left out of the export. The
 *   [composition] still carries each of them as written.
 * @property composition The composition this plan was resolved from, so an engine can negotiate it
 *   again. A [Verdict.Incapable.withoutUnsupported] plan carries it with the effects this device
 *   cannot run removed, and every other plan echoes it back unchanged. Nothing resolved is folded
 *   into it, so read [duration] for the length this export writes rather than measuring its trims.
 * @property spec The spec this plan was resolved from.
 * @param droppedEffects One [AdjustmentKind.EffectDropped] per effect taken out of [composition],
 *   which the export's [ExportStatus.Success] reports alongside what the engine changed.
 */
public class ExportPlan
  @InternalFilmstripApi
  constructor(
    public val path: ExportPath,
    public val output: OutputFormat,
    public val effectOrder: List<PlannedEffect>,
    public val estimate: ExportEstimate,
    public val parity: EffectParity,
    public val duration: Duration,
    public val copyBlockedBy: List<CopyBlocker>,
    public val inertNotices: List<InertNotice>,
    @property:InternalFilmstripApi public val composition: Composition,
    @property:InternalFilmstripApi public val spec: ExportSpec,
    internal val droppedEffects: List<Adjustment>,
  ) {
    override fun toString(): String =
      "ExportPlan(path=$path, output=$output, duration=$duration, effects=${effectOrder.size}, parity=$parity)"
  }

/**
 * The output format an [ExportPlan] resolved to.
 *
 * Only filmstrip builds one. A test makes its own with `testOutputFormat` from `filmstrip-testing`.
 *
 * @property size The output frame size, in pixels.
 * @property videoCodec The codec the video is encoded with.
 * @property audioCodec The codec the audio is encoded with.
 * @property bitrate The video bitrate the encoder is handed. Null on a copy, which writes the source's own, and on an
 * audio-only export, which writes no video.
 * @property frameRate The frame rate the export writes, in frames per second. The planner resolves it from the spec,
 * the source or a default, so it is always above zero.
 * @property audioFormat The audio format the whole composition is normalised to, or null when there
 *   is no audio.
 * @property keyFrameSpacing How many frames apart the encoder is asked to place key frames, resolved from
 * [ExportSpec.keyFrameInterval] and [frameRate]. Null on a copy, which keeps the source's own key frames, and on an
 * audio-only export, which writes no video.
 */
@Poko
public class OutputFormat
  @InternalFilmstripApi
  constructor(
    public val size: Size,
    public val videoCodec: VideoCodec,
    public val audioCodec: AudioCodec,
    public val bitrate: Bitrate?,
    public val frameRate: Int,
    public val audioFormat: AudioFormat?,
    public val keyFrameSpacing: Int?,
  ) {
    init {
      require(frameRate > 0) { "An output frame rate must be above zero, got $frameRate." }
      require(keyFrameSpacing == null || keyFrameSpacing > 0) {
        "Key frames must be at least one frame apart, got $keyFrameSpacing."
      }
    }
  }

/**
 * The sample rate and channel count the whole composition is normalised to.
 *
 * Decided once, at plan time. A composition whose channel counts cannot be mixed is refused then
 * rather than part way through an export.
 *
 * Only filmstrip builds one. A test makes its own with `testAudioFormat` from `filmstrip-testing`.
 *
 * @property sampleRate Samples per second.
 * @property channelCount How many audio channels.
 */
@Poko
public class AudioFormat
  @InternalFilmstripApi
  constructor(
    public val sampleRate: Int,
    public val channelCount: Int,
  )

/**
 * One effect, resolved: where it runs and how faithfully the preview will show it.
 *
 * Only filmstrip builds one. A test makes its own with `testPlannedEffect` from `filmstrip-testing`.
 *
 * @property spec The effect that was asked for.
 * @property stage The stage of the pipeline it runs in.
 * @property parity How closely the preview will match the export.
 * @property note What the divergence is, or null when [parity] is [EffectParity.Exact].
 */
@Poko
public class PlannedEffect
  @InternalFilmstripApi
  constructor(
    public val spec: EffectSpec,
    public val stage: EffectStage,
    public val parity: EffectParity,
    public val note: ParityNote?,
  )

/**
 * Which path an export will take.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface ExportPath {
  /**
   * No re-encode at all. Near-instant, and the video is bit-for-bit the source.
   */
  public data object Copy : ExportPath

  /**
   * Re-encode only what the trim requires, and stream-copy the rest.
   */
  public data object TrimOptimized : ExportPath

  /**
   * A full decode, effect and re-encode pass.
   */
  public data object Transcode : ExportPath

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [ExportPath]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public data object Unlisted : ExportPath

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<ExportPath> = listOf(Copy, TrimOptimized, Transcode)
  }
}

@file:OptIn(ExperimentalObjCRefinement::class)

package dev.jordond.filmstrip

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.still.StillFormat
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Duration

/**
 * Every way a [Filmstrip] operation can fail, as branchable values.
 *
 * Planning and running an export, probing a source, reading capabilities, encoding a still and drawing a frame or a
 * thumbnail all report one of these. A player reports a `PlaybackError` instead, and where its preview is planned or
 * read through the same lowering an export uses, the failure that lowering gives is mapped onto a `PlaybackError` arm.
 *
 * Nothing in filmstrip's public API throws one of these. Every entry point returns a sealed result
 * carrying the error instead. Cancellation is not an arm: cancelling the collecting scope cancels
 * the export and propagates a `CancellationException`.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
@SubclassOptInRequired(InternalFilmstripApi::class)
public interface FilmstripError {
  /**
   * Returns this member's arm of [FilmstripErrorArm], the view filmstrip's own modules switch on.
   */
  @InternalFilmstripApi
  @HiddenFromObjC
  public fun arm(): FilmstripErrorArm

  /**
   * A human-readable description, safe to log and unsuitable for parsing.
   */
  public val message: String

  /**
   * A stable name for this arm in lowercase snake case, the same on [dev.jordond.filmstrip.player.PlaybackError] where
   * an arm means the same thing.
   *
   * It is what an `else` branch logs, since a minifier can rename the class.
   */
  public val code: String

  /**
   * The device has no encoder for the requested codec.
   *
   * @property codec The codec that was asked for.
   * @property message A human-readable description of the failure.
   */
  @Poko
  public class NoEncoder(
    public val codec: VideoCodec,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.NoEncoder(this)

    override val code: String get() = "no_encoder"
  }

  /**
   * The requested resolution is outside what the encoder publishes.
   *
   * @property requested The size that was asked for.
   * @property max The largest size this encoder accepts.
   * @property message A human-readable description of the failure.
   */
  @Poko
  public class UnsupportedResolution(
    public val requested: Size,
    public val max: Size,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.UnsupportedResolution(this)

    override val code: String get() = "unsupported_resolution"
  }

  /**
   * A decoder rejected the source.
   *
   * It is reported when a decoder is configured or when a frame fails to decode. A source whose video codec the
   * platform has no decoder for is refused with this at probe, and so at plan, on every backend.
   *
   * @property codec The source codec the decoder was configured for, or the one no decoder was found for. Empty when
   *   the platform has no video decoder at all.
   * @property message A human-readable description of the failure.
   */
  @Poko
  public class DecoderRejectedInput(
    public val codec: String,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.DecoderRejectedInput(this)

    override val code: String get() = "decoder_rejected_input"
  }

  /**
   * The source is DRM-protected or otherwise not exportable.
   *
   * Also reported when previewing protected content.
   *
   * @property message A human-readable description of the failure.
   */
  @Poko
  public class SourceNotExportable(
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.SourceNotExportable(this)

    override val code: String get() = "source_not_exportable"
  }

  /**
   * The edit was refused when it was planned, for its shape or for something measured against its sources, the device
   * or another part of the edit.
   *
   * A platform call that failed while the edit ran is [Underlying] instead.
   *
   * @property problem What about the edit was refused.
   * @property message A human-readable description of the failure.
   * @property trackIndex The index of the track the problem is on, or null when it is not on one track.
   * @property clipIndex The index of the clip within that track, or null when it is not on one clip.
   */
  @Poko
  public class InvalidComposition(
    public val problem: CompositionProblem,
    override val message: String,
    public val trackIndex: Int?,
    public val clipIndex: Int?,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.InvalidComposition(this)

    override val code: String get() = "invalid_composition"
  }

  /**
   * No resolver claimed an effect on this platform, or the backend cannot lower it.
   *
   * @property specId The id of the effect that went unclaimed.
   * @property message A human-readable description of the failure, naming the backend and the
   *   context the effect was resolved in.
   */
  @Poko
  public class UnsupportedEffect(
    public val specId: EffectId,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.UnsupportedEffect(this)

    override val code: String get() = "unsupported_effect"
  }

  /**
   * An effect renders on one path but not the other, so it is refused rather than classified.
   *
   * @property specId The id of the effect that was refused.
   * @property message A human-readable description of the failure.
   */
  @Poko
  public class UnpreviewableEffect(
    public val specId: EffectId,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.UnpreviewableEffect(this)

    override val code: String get() = "unpreviewable_effect"
  }

  /**
   * A caller-supplied effect is implemented on one platform and not the other.
   *
   * A different axis from preview-versus-export: on each platform the preview and the export agree,
   * and it is Android and Apple that differ.
   *
   * @property specId The id of the effect that is missing on one platform.
   * @property message A human-readable description of the failure.
   */
  @Poko
  public class PlatformEffectAsymmetry(
    public val specId: EffectId,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.PlatformEffectAsymmetry(this)

    override val code: String get() = "platform_effect_asymmetry"
  }

  /**
   * Apple only: hardware codec access was revoked because the app was suspended.
   *
   * Neither cancellation nor a bug. Android never emits it.
   *
   * @property message A human-readable description of the failure.
   */
  @Poko
  public class InterruptedByBackgrounding(
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.InterruptedByBackgrounding(this)

    override val code: String get() = "interrupted_by_backgrounding"
  }

  /**
   * Not enough free space to write the output.
   *
   * @property requiredBytes How many bytes the output needs, or null when that is not known.
   * @property message A human-readable description of the failure.
   */
  @Poko
  public class InsufficientStorage(
    public val requiredBytes: Long?,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.InsufficientStorage(this)

    override val code: String get() = "insufficient_storage"
  }

  /**
   * The source could not be opened or read.
   *
   * @property source The source that could not be read.
   * @property message A human-readable description of the failure.
   */
  @Poko
  public class SourceUnreadable(
    public val source: String,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.SourceUnreadable(this)

    override val code: String get() = "source_unreadable"
  }

  /**
   * The destination could not be opened or written.
   *
   * @property sink The destination that could not be written.
   * @property message A human-readable description of the failure.
   */
  @Poko
  public class SinkUnwritable(
    public val sink: String,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.SinkUnwritable(this)

    override val code: String get() = "sink_unwritable"
  }

  /**
   * This target cannot write the still image format that was asked for.
   *
   * [StillFormat.Webp] is the one that is not writable everywhere. Distinct from [BackendMissing],
   * whose [BackendMissing.artifact] is a Maven coordinate: nothing a build file can add fixes this,
   * so a caller that has to run on all four targets asks for another format instead.
   *
   * @property format The format the target refused.
   * @property message A human-readable description naming the target and the format.
   */
  @Poko
  public class UnsupportedStillFormat(
    public val format: StillFormat,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.UnsupportedStillFormat(this)

    override val code: String get() = "unsupported_still_format"
  }

  /**
   * A backend that this operation needs was not registered.
   *
   * @property artifact The Maven coordinate of the missing artifact.
   * @property message A human-readable description of the failure, naming the artifact to add and
   *   the builder call that adds it.
   */
  @Poko
  public class BackendMissing(
    public val artifact: String,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.BackendMissing(this)

    override val code: String get() = "backend_missing"
  }

  /**
   * An external program this backend drives was not found, is too old to use, or was built without a part the edit
   * needs.
   *
   * Distinct from [BackendMissing], whose [BackendMissing.artifact] is a Maven coordinate: nothing
   * a build file can add fixes this one.
   *
   * @property tool The program that is missing, such as `ffmpeg`.
   * @property foundVersion What was found, when something was found but was unusable. Null when
   *   nothing was found at all.
   * @property message A human-readable description naming what to install and the minimum version.
   */
  @Poko
  public class ToolchainMissing(
    public val tool: String,
    public val foundVersion: String?,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.ToolchainMissing(this)

    override val code: String get() = "toolchain_missing"
  }

  /**
   * A probe or platform read was still running at its deadline and was stopped.
   *
   * Nothing is known about the source or the platform from it, so a later call may succeed.
   *
   * @property operation What was being read when it was stopped, such as `source probe`.
   * @property deadline How long the read was given before it was stopped.
   * @property message A human-readable description naming the read and the deadline.
   */
  @Poko
  public class TimedOut(
    public val operation: String,
    public val deadline: Duration,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.TimedOut(this)

    override val code: String get() = "timed_out"
  }

  /**
   * The overlays a stage draws could not be baked into pictures for an export.
   *
   * @property reason Why the bake could not run.
   * @property message A human-readable description of why the bake could not run.
   */
  @Poko
  public class OverlayBakeFailed(
    public val reason: Reason,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.OverlayBakeFailed(this)

    override val code: String get() = "overlay_bake_failed"

    /**
     * Why a bake could not run.
     *
     * The set is open and grows in minor versions, so a `when` over it needs an `else`.
     */
    @SubclassOptInRequired(InternalFilmstripApi::class)
    public interface Reason {
      /**
       * Nothing that draws the overlays was in composition when the bake was asked for.
       */
      public data object NotInComposition : Reason

      /**
       * What draws the overlays left composition before the bake finished, as it does when the screen is closed or
       * rebuilt. A bake asked for again once it is back can succeed.
       */
      public data object LeftComposition : Reason

      /**
       * What draws the overlays was in composition and was not drawn in time, as when it is off screen or sized to
       * nothing.
       */
      public data object NotDrawn : Reason

      /**
       * The baker failed for a reason of its own.
       */
      public data object Unknown : Reason

      public companion object {
        /**
         * Every member, in declaration order.
         */
        public val entries: List<Reason> = listOf(NotInComposition, LeftComposition, NotDrawn, Unknown)
      }
    }
  }

  /**
   * Android only: filmstrip needed the application `Context` and none was installed.
   *
   * @property message A human-readable description naming how to install one.
   */
  @Poko
  public class ContextMissing(
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.ContextMissing(this)

    override val code: String get() = "context_missing"
  }

  /**
   * A platform failure filmstrip could not classify, with whatever code the platform gave.
   *
   * @property platformCode The raw error code the platform reported, or null when it gave none.
   * @property message A human-readable description of the failure.
   */
  @Poko
  public class Underlying(
    public val platformCode: Int?,
    override val message: String,
  ) : FilmstripError {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): FilmstripErrorArm = FilmstripErrorArm.Underlying(this)

    override val code: String get() = "underlying"
  }
}

/**
 * The sealed view of [FilmstripError] that filmstrip's own modules switch on, so a `when` over it lists every member.
 *
 * Each arm mirrors the member of [FilmstripError] with the same name and is reached through [FilmstripError.arm]. It
 * shares no supertype with [FilmstripError], so a consumer's list of members still infers [FilmstripError].
 */
@InternalFilmstripApi
@HiddenFromObjC
public sealed interface FilmstripErrorArm {
  /**
   * The arm of [FilmstripError.NoEncoder].
   */
  @InternalFilmstripApi
  public class NoEncoder(
    public val source: FilmstripError.NoEncoder,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.UnsupportedResolution].
   */
  @InternalFilmstripApi
  public class UnsupportedResolution(
    public val source: FilmstripError.UnsupportedResolution,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.DecoderRejectedInput].
   */
  @InternalFilmstripApi
  public class DecoderRejectedInput(
    public val source: FilmstripError.DecoderRejectedInput,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.SourceNotExportable].
   */
  @InternalFilmstripApi
  public class SourceNotExportable(
    public val source: FilmstripError.SourceNotExportable,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.InvalidComposition].
   */
  @InternalFilmstripApi
  public class InvalidComposition(
    public val source: FilmstripError.InvalidComposition,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.UnsupportedEffect].
   */
  @InternalFilmstripApi
  public class UnsupportedEffect(
    public val source: FilmstripError.UnsupportedEffect,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.UnpreviewableEffect].
   */
  @InternalFilmstripApi
  public class UnpreviewableEffect(
    public val source: FilmstripError.UnpreviewableEffect,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.PlatformEffectAsymmetry].
   */
  @InternalFilmstripApi
  public class PlatformEffectAsymmetry(
    public val source: FilmstripError.PlatformEffectAsymmetry,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.InterruptedByBackgrounding].
   */
  @InternalFilmstripApi
  public class InterruptedByBackgrounding(
    public val source: FilmstripError.InterruptedByBackgrounding,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.InsufficientStorage].
   */
  @InternalFilmstripApi
  public class InsufficientStorage(
    public val source: FilmstripError.InsufficientStorage,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.SourceUnreadable].
   */
  @InternalFilmstripApi
  public class SourceUnreadable(
    public val source: FilmstripError.SourceUnreadable,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.SinkUnwritable].
   */
  @InternalFilmstripApi
  public class SinkUnwritable(
    public val source: FilmstripError.SinkUnwritable,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.UnsupportedStillFormat].
   */
  @InternalFilmstripApi
  public class UnsupportedStillFormat(
    public val source: FilmstripError.UnsupportedStillFormat,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.BackendMissing].
   */
  @InternalFilmstripApi
  public class BackendMissing(
    public val source: FilmstripError.BackendMissing,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.ToolchainMissing].
   */
  @InternalFilmstripApi
  public class ToolchainMissing(
    public val source: FilmstripError.ToolchainMissing,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.TimedOut].
   */
  @InternalFilmstripApi
  public class TimedOut(
    public val source: FilmstripError.TimedOut,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.OverlayBakeFailed].
   */
  @InternalFilmstripApi
  public class OverlayBakeFailed(
    public val source: FilmstripError.OverlayBakeFailed,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.ContextMissing].
   */
  @InternalFilmstripApi
  public class ContextMissing(
    public val source: FilmstripError.ContextMissing,
  ) : FilmstripErrorArm

  /**
   * The arm of [FilmstripError.Underlying].
   */
  @InternalFilmstripApi
  public class Underlying(
    public val source: FilmstripError.Underlying,
  ) : FilmstripErrorArm
}

/**
 * What about an edit [FilmstripError.InvalidComposition] refused.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
@SubclassOptInRequired(InternalFilmstripApi::class)
public interface CompositionProblem {
  /**
   * The composition has no tracks.
   */
  public data object NoTracks : CompositionProblem

  /**
   * A track after the primary carries video, and only the primary track's video is rendered.
   */
  public data object VideoOffPrimaryTrack : CompositionProblem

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
   * Two settings of the spec ask for the same thing in different ways, such as a bitrate and a quality.
   */
  public data object SpecConflict : CompositionProblem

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
   * The spec is strict and the backend would have had to change what it asked for.
   *
   * @property kind The kind of change the backend would have made.
   */
  @Poko
  public class StrictRefused(
    public val kind: AdjustmentKind,
  ) : CompositionProblem
}

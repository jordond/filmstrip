package dev.jordond.filmstrip

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.FilmstripError.Underlying.Companion.NO_PLATFORM_CODE
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.unlisted
import dev.jordond.filmstrip.still.StillFormat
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
public sealed interface FilmstripError {
  /**
   * A human-readable description, safe to log and unsuitable for parsing.
   */
  public val message: String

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
  ) : FilmstripError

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
  ) : FilmstripError

  /**
   * A decoder rejected the source.
   *
   * It is reported when a decoder is configured or when a frame fails to decode. A source whose video codec the
   * platform has no decoder for is refused with this at probe, and so at plan, on every backend.
   *
   * @property codec The source codec the decoder was configured for, or the one no decoder was found for.
   * @property message A human-readable description of the failure.
   */
  @Poko
  public class DecoderRejectedInput(
    public val codec: String,
    override val message: String,
  ) : FilmstripError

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
  ) : FilmstripError

  /**
   * The composition does not describe a valid graph: instructions that do not tile the timeline, a
   * clip with no readable track, a crop with no area.
   *
   * @property message A human-readable description of the failure.
   */
  @Poko
  public class InvalidComposition(
    override val message: String,
  ) : FilmstripError

  /**
   * No resolver claimed an effect on this platform.
   *
   * @property specId The id of the effect that went unclaimed.
   * @property message A human-readable description of the failure, naming the backend and the
   *   context the effect was resolved in.
   */
  @Poko
  public class UnsupportedEffect(
    public val specId: EffectId,
    override val message: String,
  ) : FilmstripError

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
  ) : FilmstripError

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
  ) : FilmstripError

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
  ) : FilmstripError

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
  ) : FilmstripError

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
  ) : FilmstripError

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
  ) : FilmstripError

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
  ) : FilmstripError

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
  ) : FilmstripError

  /**
   * An external program this backend drives was not found, or is too old to use.
   *
   * Distinct from [BackendMissing], whose [BackendMissing.artifact] is a Maven coordinate: nothing
   * a build file can add fixes this one. A Swift caller matching arms with `as?` gets no compile
   * error for leaving this out, and no Apple backend drives an external program, so it will not
   * reach one.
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
  ) : FilmstripError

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
  ) : FilmstripError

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
    /**
     * Why a bake could not run.
     *
     * The set is open and grows in minor versions, so a `when` over it needs an `else`.
     */
    public sealed interface Reason {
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

      /**
       * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [Reason]
       * needs an `else`.
       */
      @InternalFilmstripApi
      public data object Unlisted : Reason

      public companion object {
        /**
         * Every member, in declaration order.
         */
        public val entries: List<Reason> = listOf(NotInComposition, LeftComposition, NotDrawn, Unknown)
      }
    }
  }

  /**
   * A platform failure filmstrip could not classify, with whatever code the platform gave.
   *
   * @property platformCode The raw error code the platform reported, or [NO_PLATFORM_CODE] when
   *   the platform gave none.
   * @property message A human-readable description of the failure.
   */
  @Poko
  public class Underlying(
    public val platformCode: Int,
    override val message: String,
  ) : FilmstripError {
    public companion object {
      /**
       * Sentinel for [platformCode] when the platform reported no numeric code.
       */
      public const val NO_PLATFORM_CODE: Int = 0
    }
  }

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [FilmstripError]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public class Unlisted private constructor() : FilmstripError {
    override val message: String get() = unlisted()
  }
}

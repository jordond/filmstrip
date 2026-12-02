package dev.jordond.filmstrip.player

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import kotlin.time.Duration

/**
 * An atomic snapshot of the player, across five orthogonal axes.
 *
 * Never torn: a reader cannot see playing and errored at the same time. The constructor is marked
 * internal so a snapshot is only ever assembled where every axis is known.
 *
 * @property status Where the player is in its lifecycle.
 * @property playWhenReady Intent. Flipped synchronously by [VideoPlayer.play] and
 *   [VideoPlayer.pause], and never by buffering, so this is what a play or pause button reads.
 * @property isStalled Data. True when playback cannot advance at the current position, so this is
 *   what a spinner reads.
 * @property isSeeking True when a seek has been issued and its frame has not been presented.
 * @property duration The loaded composition's duration, or null when none is loaded.
 * @property shuttleRate The rate of the shuttle that is running, or null when none is. See
 * [PlayerTransport.beginShuttle].
 */
@Immutable
@Poko
public class PlayerState
  @InternalFilmstripApi
  constructor(
    public val status: PlaybackStatus,
    public val playWhenReady: Boolean,
    public val isStalled: Boolean,
    public val isSeeking: Boolean,
    public val duration: Duration?,
    public val shuttleRate: Float?,
  ) {
    /**
     * Strictly playing: ready, wanted, and not stalled.
     *
     * Answers "is video advancing", so it drives analytics rather than buttons. It is false while
     * buffering even though the user pressed play.
     *
     * On Android it stays true through a scrub of a playing player, though media3 holds the picture on each frame the
     * scrub seeks to until [PlayerTransport.endScrub].
     */
    public val isPlaying: Boolean
      get() = status == PlaybackStatus.Ready && playWhenReady && !isStalled

    /**
     * True when something is in flight that the user should see a spinner for.
     */
    public val isBusy: Boolean
      get() = status == PlaybackStatus.Preparing || isStalled || isSeeking

    /**
     * True when a composition is loaded and presentable.
     */
    public val hasComposition: Boolean
      get() = status == PlaybackStatus.Ready || status == PlaybackStatus.Ended

    public companion object {
      /**
       * Idle, not wanted, not stalled, not seeking, no duration, no shuttle.
       */
      public val Initial: PlayerState = PlayerState(PlaybackStatus.Idle, false, false, false, null, shuttleRate = null)
    }
  }

/**
 * Where the player is in its lifecycle.
 *
 * [Ready] means presentable, not buffered: whether data is available is [PlayerState.isStalled], on
 * its own axis.
 */
public sealed interface PlaybackStatus {
  /**
   * No composition set.
   */
  public data object Idle : PlaybackStatus

  /**
   * A composition is being prepared.
   */
  public data object Preparing : PlaybackStatus

  /**
   * Presentable.
   */
  public data object Ready : PlaybackStatus

  /**
   * Playback reached the end of the composition.
   */
  public data object Ended : PlaybackStatus

  /**
   * Playback failed.
   *
   * @property error Why it failed.
   */
  @Poko
  public class Error(
    public val error: PlaybackError,
  ) : PlaybackStatus

  /**
   * The player was closed. Terminal: no flow of this player emits again.
   */
  public data object Released : PlaybackStatus
}

/**
 * Why playback failed.
 *
 * Everything a player reports carries one of these, its status, its events, setting a composition and reading a frame
 * back alike. A preview planned or read through the lowering an export uses fails there with a [FilmstripError], which
 * the player maps onto the arm here that means the same thing to playback.
 */
public sealed interface PlaybackError {
  /**
   * A human-readable description, safe to log and unsuitable for parsing.
   */
  public val message: String

  /**
   * A stable name for this arm in lowercase snake case, the same on [dev.jordond.filmstrip.FilmstripError] where an
   * arm means the same thing.
   *
   * It is what an `else` branch logs, since a minifier can rename the class.
   */
  public val code: String

  /**
   * The source could not be opened or read.
   */
  @Poko
  public class SourceUnreadable(
    override val message: String,
  ) : PlaybackError {
    override val code: String get() = "source_unreadable"
  }

  /**
   * The preview cannot be played here.
   *
   * The container or codec is one this platform cannot play, or the backend refused the composition or one of its
   * effects. A composition an export of the same edit fails as invalid reads as this, with the same message.
   */
  @Poko
  public class UnsupportedFormat(
    override val message: String,
  ) : PlaybackError {
    override val code: String get() = "unsupported_format"
  }

  /**
   * No decoder was available, or every decode session was already taken.
   */
  @Poko
  public class DecoderUnavailable(
    override val message: String,
  ) : PlaybackError {
    override val code: String get() = "decoder_unavailable"
  }

  /**
   * The source is DRM-protected. It cannot be previewed with effects applied, and it cannot be
   * exported either.
   */
  @Poko
  public class SourceNotExportable(
    override val message: String,
  ) : PlaybackError {
    override val code: String get() = "source_not_exportable"
  }

  /**
   * A backend the preview needs was not registered.
   *
   * With no preview backend this names `filmstrip-player`. A browser also reports it when `webCodecsBackend()` is not
   * registered, naming `filmstrip-transform-webcodecs`.
   *
   * @property artifact The Maven coordinate that supplies the backend.
   */
  @Poko
  public class BackendMissing(
    public val artifact: String,
    override val message: String,
  ) : PlaybackError {
    override val code: String get() = "backend_missing"
  }

  /**
   * A filmstrip artifact on the classpath was built for another version than the core it runs on, so the preview has
   * nothing registered to play with.
   *
   * @property artifact The Maven coordinate of the first mismatched artifact, in name order.
   * @property artifactVersion The version [artifact] was built for.
   * @property coreVersion The version of the core that is running.
   */
  @Poko
  public class VersionMismatch(
    public val artifact: String,
    public val artifactVersion: String,
    public val coreVersion: String,
    override val message: String,
  ) : PlaybackError {
    override val code: String get() = "version_mismatch"
  }

  /**
   * An external program the preview drives was not found, is too old to use, or was built without a part the edit
   * needs.
   *
   * @property tool The program that is missing, such as `ffmpeg`.
   * @property foundVersion What was found, when something was found but was unusable. Null when nothing was found.
   */
  @Poko
  public class ToolchainMissing(
    public val tool: String,
    public val foundVersion: String?,
    override val message: String,
  ) : PlaybackError {
    override val code: String get() = "toolchain_missing"
  }

  /**
   * Android only: the preview needed the application `Context` and none was installed.
   */
  @Poko
  public class ContextMissing(
    override val message: String,
  ) : PlaybackError {
    override val code: String get() = "context_missing"
  }

  /**
   * A platform failure filmstrip could not classify.
   *
   * @property platformCode The platform's own error code, or null when it gave none.
   */
  @Poko
  public class Underlying(
    public val platformCode: Int?,
    override val message: String,
  ) : PlaybackError {
    override val code: String get() = "underlying"
  }
}

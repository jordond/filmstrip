package dev.jordond.filmstrip.player

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.FilmstripImplementation
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.ExportSpec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.jvm.JvmInline
import kotlin.time.Duration

/**
 * Names a [PlayerEngine] for diagnostics.
 *
 * Read it off [PlayerEngine.id]. Namespace the value like a package, `filmstrip.exoplayer`, so two engines cannot
 * collide.
 *
 * @property value The identifier as text, the way it reads in a message or a diagnostic.
 */
@JvmInline
@InternalFilmstripApi
public value class PlayerEngineId(
  public val value: String,
) {
  /**
   * Prints the identifier as it was given.
   *
   * @return The [value], with nothing added.
   */
  override fun toString(): String = value
}

/**
 * A playback engine, the platform half of a [VideoPlayer].
 *
 * A [PlayerEngineFactory] builds one per player, and the [VideoPlayer] built over it is what a caller holds. Each
 * target's engine lives in `filmstrip-player`.
 */
@OptIn(FilmstripImplementation::class)
@InternalFilmstripApi
public interface PlayerEngine : PlayerTransport {
  /**
   * A stable identifier for diagnostics, such as `filmstrip.exoplayer`.
   */
  public val id: PlayerEngineId

  /**
   * What this engine can do, as it finds it on this device.
   */
  public val features: PlayerFeatures

  /**
   * Reads rendered frames back out of the preview pipeline. Required, not optional.
   */
  public val readback: PreviewFrameReadback

  /**
   * The dispatcher every call on this engine has to arrive on.
   *
   * A caller on another thread hands its call over through [runOnEngine]. The engine's own callbacks already run here.
   */
  public val commandDispatcher: CoroutineDispatcher

  /**
   * Loads a composition, or replaces the current one.
   *
   * Implementations must classify the diff against what is already loaded rather than rebuilding
   * unconditionally. A structural change forces a decoder reinitialisation costing tens to low
   * hundreds of milliseconds: clips added, removed, reordered, or a trim that changes duration. A
   * change confined to effect parameters must not, and instead updates the live parameter objects
   * the pipeline already holds and redraws. Setting an equal composition must do nothing at all.
   *
   * @param request What to load, and how.
   * @param callback Receives the outcome exactly once.
   * @return a handle that cancels the request.
   */
  public fun setComposition(
    request: SetCompositionRequest,
    callback: SetCompositionCallback,
  ): Cancellable

  /**
   * Registers a listener for state, events, position and preview info.
   *
   * @return a handle that unregisters the listener when cancelled.
   */
  public fun addListener(listener: EngineListener): Cancellable

  /**
   * Releases every resource. Idempotent.
   *
   * Afterwards a load is answered at once with [SetCompositionResult.Superseded] and nothing more is reported.
   */
  public fun dispose()
}

/**
 * Runs [block] on this engine's [PlayerEngine.commandDispatcher].
 *
 * The block runs before this returns when the caller is already there. Otherwise it is queued behind every call
 * handed over before it, so calls from one thread keep their order.
 *
 * @param block The work to run on the engine's thread.
 */
@InternalFilmstripApi
public fun PlayerEngine.runOnEngine(block: () -> Unit) {
  val dispatcher = commandDispatcher
  if (dispatcher.isDispatchNeeded(EmptyCoroutineContext)) {
    dispatcher.dispatch(EmptyCoroutineContext, Runnable { block() })
  } else {
    block()
  }
}

/**
 * Builds a [PlayerEngine], or declines.
 *
 * Factories are asked newest registration first, so one registered later overrides one registered
 * earlier.
 */
@InternalFilmstripApi
public fun interface PlayerEngineFactory {
  /**
   * Builds an engine for [config].
   *
   * @param config How the player should be built.
   * @param components The registry the owning `Filmstrip` was built with, holding the same
   *   resolvers and probers an export runs through.
   * @return an engine, or null to defer to the next factory.
   */
  public fun create(
    config: PlayerConfig,
    components: FilmstripComponents,
  ): PlayerEngine?
}

/**
 * How a player should be built.
 *
 * @property qualityPolicy How hard the preview may work.
 * @property exportSpec The export this preview stands in for. The preview renders at the HDR grade that export resolves
 * to, read from the whole spec since [dev.jordond.filmstrip.export.HdrMode.Auto] depends on the rest of it. Only the
 * grade is mirrored. Height, frame rate, codec and bitrate do not reach the preview's frame, and `strict` refuses no
 * preview, so a strict spec previews the grade it would have conceded to.
 */
@Immutable
@Poko
public class PlayerConfig(
  public val qualityPolicy: PreviewQualityPolicy = PreviewQualityPolicy.Full,
  public val exportSpec: ExportSpec = ExportSpec(),
) {
  /**
   * A copy that trades preview quality for speed by [qualityPolicy].
   */
  public fun withQualityPolicy(qualityPolicy: PreviewQualityPolicy): PlayerConfig = copy(qualityPolicy = qualityPolicy)

  /**
   * A copy that previews the export [exportSpec] describes.
   */
  public fun withExportSpec(exportSpec: ExportSpec): PlayerConfig = copy(exportSpec = exportSpec)

  private fun copy(
    qualityPolicy: PreviewQualityPolicy = this.qualityPolicy,
    exportSpec: ExportSpec = this.exportSpec,
  ): PlayerConfig = PlayerConfig(qualityPolicy, exportSpec)
}

/**
 * Sends [next] to this player, one setter call for each field that differs from [previous].
 *
 * A null [previous] sends every field. Each field of [PlayerConfig] is forwarded here and nowhere else, so a field
 * added to the config gains its setter call in this function.
 *
 * @param next The config the player should now follow.
 * @param previous The config the player already follows, or null when nothing has been sent.
 */
@InternalFilmstripApi
public fun VideoPlayer.applyConfig(
  next: PlayerConfig,
  previous: PlayerConfig?,
) {
  if (previous == null || next.qualityPolicy != previous.qualityPolicy) setQualityPolicy(next.qualityPolicy)
  if (previous == null || next.exportSpec != previous.exportSpec) setExportSpec(next.exportSpec)
}

/**
 * What to load, and how.
 *
 * @property composition The composition to present.
 * @property startAt Where to start, or null to hold the current position. Holding it is
 *   almost always right, since a structural edit rebuilds the pipeline and dropping the playhead
 *   back to zero on every clip reorder reads as a bug.
 * @property playWhenReady Whether playback should start once the composition is presentable. False leaves a playing
 *   preview playing, and only [PlayerEngine.pause] stops one.
 */
@Poko
public class SetCompositionRequest(
  public val composition: Composition,
  public val startAt: Duration? = null,
  public val playWhenReady: Boolean = false,
) {
  /**
   * A copy that loads [composition].
   */
  public fun withComposition(composition: Composition): SetCompositionRequest = copy(composition = composition)

  /**
   * A copy that starts at [startAt], or holds the current position when null.
   */
  public fun withStartAt(startAt: Duration?): SetCompositionRequest = copy(startAt = startAt)

  /**
   * A copy that starts playing once presentable when [playWhenReady] is true.
   */
  public fun withPlayWhenReady(playWhenReady: Boolean): SetCompositionRequest = copy(playWhenReady = playWhenReady)

  private fun copy(
    composition: Composition = this.composition,
    startAt: Duration? = this.startAt,
    playWhenReady: Boolean = this.playWhenReady,
  ): SetCompositionRequest = SetCompositionRequest(composition, startAt, playWhenReady)
}

/**
 * Receives the outcome of one [PlayerEngine.setComposition].
 */
public fun interface SetCompositionCallback {
  /**
   * Called exactly once per request.
   */
  public fun onResult(result: SetCompositionResult)
}

/**
 * The outcome of setting a composition.
 */
public sealed interface SetCompositionResult {
  /**
   * The composition is loaded and presentable.
   *
   * @property duration The loaded composition's duration.
   */
  @Poko
  public class Success(
    public val duration: Duration,
  ) : SetCompositionResult

  /**
   * The composition could not be loaded.
   *
   * @property error Why it failed.
   */
  @Poko
  public class Failure(
    public val error: PlaybackError,
  ) : SetCompositionResult

  /**
   * A later request or `close()` ended this load before it completed.
   *
   * A load asked of a closed player or a released engine gets this at once.
   */
  public data object Superseded : SetCompositionResult
}

/**
 * Receives an engine's state and event pushes.
 */
@InternalFilmstripApi
public interface EngineListener {
  /**
   * A new state snapshot. Delivered whenever any axis changes.
   */
  public fun onStateChanged(state: PlayerState)

  /**
   * An edge fact. Delivered once, with no replay.
   */
  public fun onEvent(event: PlaybackEvent)

  /**
   * The playhead moved. Delivered often, so keep the implementation cheap.
   */
  public fun onPosition(position: Duration)

  /**
   * What the preview is delivering changed.
   */
  public fun onPreviewInfo(info: PreviewInfo)

  /**
   * The frame at the playhead changed while the playhead stayed where it was.
   *
   * Delivered once the changed frame can be read back, which is what sends a surface drawing the readback to read it.
   */
  public fun onFrameRedrawn(): Unit = Unit
}

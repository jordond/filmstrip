package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripImplementation
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Composition
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlin.time.Duration

/**
 * A player over a [Composition].
 *
 * Implemented by filmstrip, never by a consumer, which [FilmstripImplementation] enforces. State, events and the
 * playhead come in a coroutine form and a listener form, so a caller without coroutines loses nothing.
 *
 * Callable from any thread. Commands apply in the order they were called, and every listener runs on the player's
 * thread.
 */
@SubclassOptInRequired(FilmstripImplementation::class)
public interface VideoPlayer :
  PlayerTransport,
  AutoCloseable {
  /**
   * Serialised, in-order, internally consistent snapshots. Never torn across axes.
   */
  public val state: StateFlow<PlayerState>

  /**
   * Edge facts, delivered losslessly to keeping-up collectors, with no replay.
   *
   * Subscribe before issuing commands.
   */
  public val events: SharedFlow<PlaybackEvent>

  /**
   * What the preview is actually delivering, including its parity and per-property fidelity.
   */
  public val previewInfo: StateFlow<PreviewInfo>

  /**
   * What this backend can do on this device.
   */
  public val features: PlayerFeatures

  /**
   * Reads rendered preview frames back, post-effects and pre-encode.
   */
  public val readback: PreviewFrameReadback

  /**
   * The engine this player drives, or null when no backend is attached.
   *
   * A platform surface finds the engine it draws through here.
   *
   * @return The engine, or null.
   */
  @InternalFilmstripApi
  public fun engine(): PlayerEngine?

  /**
   * Reads the playhead.
   *
   * Optimistic: a seek's target is returned as soon as it is issued, before the backend has landed on it, so a scrubber
   * thumb does not snap back to where it was under the user's finger. A relaxed seek moves it once more when it lands,
   * to the frame it landed on, which can be before the target on the browser and Apple.
   *
   * While playing this is the playback clock, which on Android can read a slot or two off the frame on the surface.
   * On Android, Apple and the JVM, once a pause has settled it is the time of the frame on the surface, so a frame read
   * at it is that picture and a step of one frame either way lands on the frames beside it. That is held against the
   * surface itself on Android, against a frame read at it on Apple, and against the frame last presented on the JVM.
   * Apple's clock can stop past the middle of a frame, where it rounds to the next slot, so a pause that stops there
   * moves its picture on to that frame. The browser reports its playback clock when paused, and is not tested against
   * its picture.
   *
   * Two readings are no frame's time. A player that has ended reads the duration, where the edit has no frame, so a
   * frame read at it and a step from it are not held to the above. And an Android player with no surface attached
   * draws no frame, so once paused it reads the slot its playback clock stopped in.
   *
   * On Android a play from a pause never reads behind the paused frame. Where that frame is one the edit holds over
   * several slots, as a slowed clip or a source slower than the output does, the frame is decoded again from its first
   * slot and the position stays on the paused slot until the clock has come back up to it. That takes up to the length
   * of the hold, about 31 slots at a speed of 1/32.
   *
   * @return the current position.
   */
  public fun currentPosition(): Duration

  /**
   * Observes the playhead as a cold flow.
   *
   * Emits at most once per [tick] of media time, snapped to that grid. Pass [Duration.ZERO] for
   * every UI frame, which is only worth it for a smooth scrubber thumb, and even then prefer
   * drawing over recomposing.
   *
   * @param tick The grid to snap emissions to, or [Duration.ZERO] for every update.
   * @return a cold flow of playhead positions.
   */
  public fun positionFlow(tick: Duration): Flow<Duration>

  /**
   * Counts the frames that changed with the playhead standing still, which a playhead reading alone can't report.
   *
   * Moves on a parameter edit reaching a frame and on a load presenting its first one. A player with nothing behind it
   * never moves.
   */
  @InternalFilmstripApi
  public fun frameRevision(): Flow<Int> = flowOf(0)

  /**
   * Loads a composition, or replaces the current one, suspending until it is presentable.
   *
   * Cheap to call repeatedly with a changed value. An equal composition does nothing, a change
   * confined to effect parameters updates the live pipeline and redraws, and only a structural
   * change rebuilds: clips added, removed, reordered, or a trim that changes duration. Debounce
   * structural edits so a drag-reorder issues one rebuild rather than thirty.
   *
   * @param composition The composition to present, the same value that goes to `export`.
   * @param startAt Where to start, or null to hold the current position.
   * @param playWhenReady Whether playback should start once the composition is presentable. False leaves a playing
   *   preview playing, and only [pause] stops one.
   * @return whether the composition loaded, failed, or was superseded by a later call.
   */
  public suspend fun setComposition(
    composition: Composition,
    startAt: Duration? = null,
    playWhenReady: Boolean = false,
  ): SetCompositionResult

  /**
   * The callback form of [setComposition], for callers without coroutines.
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
   * Observes state without coroutines.
   *
   * @return a handle that unregisters the listener when cancelled.
   */
  public fun addStateListener(listener: PlayerStateListener): Cancellable

  /**
   * Observes events without coroutines.
   *
   * @return a handle that unregisters the listener when cancelled.
   */
  public fun addEventListener(listener: PlaybackEventListener): Cancellable

  /**
   * Observes the playhead without coroutines, at most once per [tick].
   *
   * Reads the same playhead as [positionFlow]. The current position arrives as soon as the listener is registered, a
   * seek's target arrives as soon as it is issued, and a relaxed seek's landing arrives when it lands.
   *
   * @param tick The grid to snap callbacks to.
   * @param listener Receives each tick.
   * @return a handle that unregisters the listener when cancelled.
   */
  public fun addPositionListener(
    tick: Duration,
    listener: PlayerPositionListener,
  ): Cancellable

  /**
   * Releases every resource. Idempotent.
   *
   * [state] reads [PlaybackStatus.Released] as soon as this returns. Afterwards both `setComposition` forms answer
   * [SetCompositionResult.Superseded] at once, transport calls do nothing and no event is emitted.
   */
  override fun close()
}

/**
 * Receives [PlayerState] snapshots.
 */
public fun interface PlayerStateListener {
  /**
   * Called on every state change, on filmstrip's player dispatcher.
   */
  public fun onStateChanged(state: PlayerState)
}

/**
 * Receives [PlaybackEvent] edges.
 */
public fun interface PlaybackEventListener {
  /**
   * Called once per event, with no replay for late subscribers.
   */
  public fun onEvent(event: PlaybackEvent)
}

/**
 * Receives playhead ticks.
 */
public fun interface PlayerPositionListener {
  /**
   * Called at most once per requested tick of media time.
   */
  public fun onPosition(position: Duration)
}

package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripImplementation
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.diagnostics.reportPlaybackFailure
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.export.EngineComponents
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.EngineListener
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackEventListener
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerEngine
import dev.jordond.filmstrip.player.PlayerFeatures
import dev.jordond.filmstrip.player.PlayerPositionListener
import dev.jordond.filmstrip.player.PlayerState
import dev.jordond.filmstrip.player.PlayerStateListener
import dev.jordond.filmstrip.player.PreviewFrameReadback
import dev.jordond.filmstrip.player.PreviewInfo
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.ReadbackResult
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionCallback
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.VideoPlayer
import dev.jordond.filmstrip.player.previewFrameReadback
import dev.jordond.filmstrip.player.runOnEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update
import kotlin.coroutines.resume
import kotlin.time.Duration

@OptIn(FilmstripImplementation::class, ExperimentalAtomicApi::class)
internal class EngineVideoPlayer(
  private val engine: PlayerEngine,
  initial: Composition,
  private val components: EngineComponents,
) : VideoPlayer {
  private val closed = AtomicBoolean(false)
  private val _state = MutableStateFlow(PlayerState.Initial)
  private val _previewInfo = MutableStateFlow(EMPTY_PREVIEW_INFO)
  private val _events =
    MutableSharedFlow<PlaybackEvent>(
      replay = 0,
      extraBufferCapacity = EVENT_BUFFER,
    )
  private val positionState = MutableStateFlow(Duration.ZERO)
  private val frameRevisionState = MutableStateFlow(0)

  private val stateListeners = AtomicReference<List<StateListenerEntry>>(emptyList())
  private val eventListeners = AtomicReference<List<PlaybackEventListener>>(emptyList())
  private val positionListeners = AtomicReference<List<PositionListenerEntry>>(emptyList())
  private val listenerHandle = AtomicReference<Cancellable?>(null)

  @Volatile
  private var composition: Composition = initial

  private var reported: PlaybackError? = null

  private val engineListener =
    object : EngineListener {
      override fun onStateChanged(state: PlayerState) {
        if (closed.load()) return
        _state.value = state
        reportFailure(state.status)
        stateListeners.load().forEach { it.deliver(state) }
      }

      override fun onEvent(event: PlaybackEvent) {
        if (closed.load()) return
        if (event == PlaybackEvent.FirstFrameRendered) onFrameRedrawn()
        _events.tryEmit(event)
        eventListeners.load().forEach { it.onEvent(event) }
      }

      override fun onFrameRedrawn() {
        if (closed.load()) return
        frameRevisionState.update { it + 1 }
      }

      override fun onPosition(position: Duration) {
        if (closed.load()) return
        positionState.value = position
        tellPosition(position)
      }

      override fun onPreviewInfo(info: PreviewInfo) {
        if (closed.load()) return
        _previewInfo.value = info
      }
    }

  init {
    onEngine {
      listenerHandle.store(engine.addListener(engineListener))
      engine.setComposition(SetCompositionRequest(initial)) { }
    }
  }

  override val state: StateFlow<PlayerState> get() = _state.asStateFlow()

  override val events: SharedFlow<PlaybackEvent> get() = _events.asSharedFlow()

  override val previewInfo: StateFlow<PreviewInfo> get() = _previewInfo.asStateFlow()

  override fun frameRevision(): Flow<Int> = frameRevisionState

  override val features: PlayerFeatures get() = engine.features

  override val readback: PreviewFrameReadback =
    previewFrameReadback { position, callback ->
      handOver(onSkip = { callback.onReadback(ReadbackResult.Failure(PlaybackError.Released(CLOSED))) }) {
        engine.readback.requestFrame(position, callback)
      }
    }

  override fun engine(): PlayerEngine = engine

  override fun currentPosition(): Duration = positionState.value

  override fun positionFlow(tick: Duration): Flow<Duration> =
    if (tick <= Duration.ZERO) {
      positionState
    } else {
      positionState.map { it.snapTo(tick) }.distinctUntilChanged()
    }

  override suspend fun setComposition(
    composition: Composition,
    startAt: Duration?,
    playWhenReady: Boolean,
  ): SetCompositionResult =
    suspendCancellableCoroutine { continuation ->
      val handle =
        setComposition(SetCompositionRequest(composition, startAt, playWhenReady)) { result ->
          continuation.resume(result)
        }
      continuation.invokeOnCancellation { handle.cancel() }
    }

  override fun setComposition(
    request: SetCompositionRequest,
    callback: SetCompositionCallback,
  ): Cancellable {
    if (closed.load()) {
      callback.onResult(SetCompositionResult.Superseded)
      return Cancellable { }
    }
    composition = request.composition
    return handOver(onSkip = { callback.onResult(SetCompositionResult.Superseded) }) {
      engine.setComposition(request, callback)
    }
  }

  override fun seekTo(
    position: Duration,
    accuracy: SeekAccuracy,
  ) {
    if (closed.load()) return
    positionState.value = position
    onEngine {
      tellPosition(position)
      engine.seekTo(position, accuracy)
    }
  }

  override fun play(): Unit = command { play() }

  override fun pause(): Unit = command { pause() }

  override fun stepFrames(frames: Int): Unit = command { stepFrames(frames) }

  override fun beginScrub(): Unit = command { beginScrub() }

  override fun endScrub(): Unit = command { endScrub() }

  override fun beginShuttle(rate: Float): Unit = command { beginShuttle(rate) }

  override fun endShuttle(): Unit = command { endShuttle() }

  override fun setVolume(volume: Float): Unit = command { setVolume(volume) }

  override fun setLoopRange(range: TimeRange?): Unit = command { setLoopRange(range) }

  override fun setPlaybackRange(range: TimeRange?): Unit = command { setPlaybackRange(range) }

  override fun setQualityPolicy(policy: PreviewQualityPolicy): Unit = command { setQualityPolicy(policy) }

  override fun setExportSpec(spec: ExportSpec): Unit = command { setExportSpec(spec) }

  private inline fun command(crossinline block: PlayerEngine.() -> Unit) {
    if (!closed.load()) onEngine { engine.block() }
  }

  private fun onEngine(block: () -> Unit) {
    engine.runOnEngine { if (!closed.load()) block() }
  }

  private fun handOver(
    onSkip: () -> Unit,
    start: () -> Cancellable,
  ): Cancellable {
    val cancelled = AtomicBoolean(false)
    val handle = AtomicReference<Cancellable?>(null)
    engine.runOnEngine {
      when {
        cancelled.load() -> Unit
        closed.load() -> onSkip()
        else -> handle.store(start())
      }
    }
    return Cancellable {
      if (cancelled.compareAndSet(expectedValue = false, newValue = true)) {
        engine.runOnEngine { handle.exchange(null)?.cancel() }
      }
    }
  }

  override fun addStateListener(listener: PlayerStateListener): Cancellable {
    val entry = StateListenerEntry(listener)
    if (closed.load()) {
      engine.runOnEngine { entry.deliver(_state.value) }
      return Cancellable { }
    }
    stateListeners.update { it + entry }
    engine.runOnEngine { entry.deliver(_state.value) }
    return Cancellable { stateListeners.update { it - entry } }
  }

  override fun addEventListener(listener: PlaybackEventListener): Cancellable {
    if (closed.load()) return Cancellable { }
    val entry = PlaybackEventListener { listener.onEvent(it) }
    eventListeners.update { it + entry }
    return Cancellable { eventListeners.update { it - entry } }
  }

  private fun reportFailure(status: PlaybackStatus) {
    if (status !is PlaybackStatus.Error) {
      reported = null
      return
    }
    if (status.error == reported) return
    reported = status.error
    components.reportPlaybackFailure(status.error, composition)
  }

  override fun addPositionListener(
    tick: Duration,
    listener: PlayerPositionListener,
  ): Cancellable {
    val entry = PositionListenerEntry(tick, listener)
    if (closed.load()) {
      engine.runOnEngine { entry.deliver(positionState.value) }
      return Cancellable { }
    }
    positionListeners.update { it + entry }
    engine.runOnEngine { entry.deliver(positionState.value) }
    return Cancellable { positionListeners.update { it - entry } }
  }

  private fun tellPosition(position: Duration) {
    positionListeners.load().forEach { it.deliver(position) }
  }

  override fun close() {
    if (!closed.compareAndSet(expectedValue = false, newValue = true)) return
    val last = _state.value
    val released =
      PlayerState(PlaybackStatus.Released, last.playWhenReady, last.isStalled, false, last.duration, last.shuttleRate)
    _state.value = released
    val told = stateListeners.exchange(emptyList())
    positionListeners.store(emptyList())
    eventListeners.store(emptyList())
    engine.runOnEngine {
      listenerHandle.exchange(null)?.cancel()
      engine.dispose()
      told.forEach { it.deliver(released) }
    }
  }

  private class StateListenerEntry(
    private val listener: PlayerStateListener,
  ) {
    private var last: PlayerState? = null

    fun deliver(state: PlayerState) {
      if (state == last) return
      last = state
      listener.onStateChanged(state)
    }
  }

  private class PositionListenerEntry(
    private val tick: Duration,
    private val listener: PlayerPositionListener,
  ) {
    private var last: Duration? = null

    fun deliver(position: Duration) {
      val snapped = position.snapTo(tick)
      if (snapped == last) return
      last = snapped
      listener.onPosition(snapped)
    }
  }

  private companion object {
    const val EVENT_BUFFER = 64

    const val CLOSED = "The player was closed before this frame was read."

    val EMPTY_PREVIEW_INFO =
      PreviewInfo(
        outputSize = Size(0, 0),
        renderScale = 1f,
        parity = EffectParity.Exact,
        parityNotes = emptyList(),
        fidelity = emptyList(),
        inertNotices = emptyList(),
      )
  }
}

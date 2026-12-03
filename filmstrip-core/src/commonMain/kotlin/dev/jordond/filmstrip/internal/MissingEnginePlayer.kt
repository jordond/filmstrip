package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripImplementation
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration

@OptIn(FilmstripImplementation::class, ExperimentalAtomicApi::class)
internal class MissingEnginePlayer(
  private val error: PlaybackError,
) : VideoPlayer {
  constructor(message: String) : this(PlaybackError.BackendMissing(artifact = PLAYER_ARTIFACT, message = message))

  private val _state =
    MutableStateFlow(PlayerState(PlaybackStatus.Error(error), false, false, false, null, shuttleRate = null))
  private val _previewInfo = MutableStateFlow(EMPTY_PREVIEW_INFO)
  private val closed = AtomicBoolean(false)
  private var stateListeners: List<PlayerStateListener> = emptyList()
  private val _events = MutableSharedFlow<PlaybackEvent>(replay = 0, extraBufferCapacity = 1)

  override val state: StateFlow<PlayerState> get() = _state

  override val events: SharedFlow<PlaybackEvent> get() = _events.asSharedFlow()

  override val previewInfo: StateFlow<PreviewInfo> get() = _previewInfo

  override val features: PlayerFeatures = PlayerFeatures(emptySet())

  override fun engine(): PlayerEngine? = null

  override val readback: PreviewFrameReadback =
    previewFrameReadback { _, callback ->
      callback.onReadback(ReadbackResult.Failure(error))
      Cancellable { }
    }

  override fun currentPosition(): Duration = Duration.ZERO

  override fun positionFlow(tick: Duration): Flow<Duration> = flowOf(Duration.ZERO)

  override suspend fun setComposition(
    composition: Composition,
    startAt: Duration?,
    playWhenReady: Boolean,
  ): SetCompositionResult = if (closed.load()) SetCompositionResult.Superseded else SetCompositionResult.Failure(error)

  override fun setComposition(
    request: SetCompositionRequest,
    callback: SetCompositionCallback,
  ): Cancellable {
    callback.onResult(if (closed.load()) SetCompositionResult.Superseded else SetCompositionResult.Failure(error))
    return Cancellable { }
  }

  override fun play(): Unit = Unit

  override fun pause(): Unit = Unit

  override fun seekTo(
    position: Duration,
    accuracy: SeekAccuracy,
  ): Unit = Unit

  override fun stepFrames(frames: Int): Unit = Unit

  override fun beginScrub(): Unit = Unit

  override fun endScrub(): Unit = Unit

  override fun beginShuttle(rate: Float): Unit = Unit

  override fun endShuttle(): Unit = Unit

  override fun setVolume(volume: Float): Unit = Unit

  override fun setLoopRange(range: TimeRange?): Unit = Unit

  override fun setPlaybackRange(range: TimeRange?): Unit = Unit

  override fun setQualityPolicy(policy: PreviewQualityPolicy): Unit = Unit

  override fun setExportSpec(spec: ExportSpec): Unit = Unit

  override fun addStateListener(listener: PlayerStateListener): Cancellable {
    listener.onStateChanged(_state.value)
    if (closed.load()) return Cancellable { }
    stateListeners = stateListeners + listener
    return Cancellable { stateListeners = stateListeners - listener }
  }

  override fun addEventListener(listener: PlaybackEventListener): Cancellable = Cancellable { }

  override fun addPositionListener(
    tick: Duration,
    listener: PlayerPositionListener,
  ): Cancellable {
    listener.onPosition(Duration.ZERO)
    return Cancellable { }
  }

  override fun close() {
    if (!closed.compareAndSet(expectedValue = false, newValue = true)) return
    val released = PlayerState(PlaybackStatus.Released, false, false, false, null, shuttleRate = null)
    _state.value = released
    val told = stateListeners
    stateListeners = emptyList()
    told.forEach { it.onStateChanged(released) }
  }

  private companion object {
    const val PLAYER_ARTIFACT = "dev.jordond.filmstrip:filmstrip-player"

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

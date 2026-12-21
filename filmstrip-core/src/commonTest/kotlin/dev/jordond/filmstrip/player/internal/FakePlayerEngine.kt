package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.player.EngineListener
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerEngineId
import dev.jordond.filmstrip.player.PlayerFeature
import dev.jordond.filmstrip.player.PlayerFeatures
import dev.jordond.filmstrip.player.PlayerState
import dev.jordond.filmstrip.player.PreviewFrameReadback
import dev.jordond.filmstrip.player.PreviewInfo
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionCallback
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.previewFrameReadback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

internal class FakePlayerEngine(
  parent: CoroutineScope,
  positionTick: Duration = 16.milliseconds,
  timeSource: TimeSource = TimeSource.Monotonic,
  claimed: Set<PlayerFeature> = emptySet(),
) : BasePlayerEngine(parent, positionTick, timeSource) {
  val platform: FakePlatformSeek = FakePlatformSeek()
  val scrubbing: MutableList<Boolean> = mutableListOf()
  val shuttling: MutableList<Boolean> = mutableListOf()
  val steps: MutableList<Int> = mutableListOf()

  var shuttleSpan: ClosedRange<Duration>? = null

  var slot: Duration? = null

  var position: Duration = Duration.ZERO

  var throwOnWrapSeek: Boolean = false

  val wrapFlag: Boolean get() = isWrapSeek
  var plays: Int = 0
    private set
  var pauses: Int = 0
    private set
  var releases: Int = 0
    private set

  override val id: PlayerEngineId = PlayerEngineId("filmstrip.fake")

  override val features: PlayerFeatures = PlayerFeatures(claimed)

  override val readback: PreviewFrameReadback = previewFrameReadback { _, _ -> Cancellable { } }

  fun launchOnEngine(block: suspend () -> Unit): Job = scope.launch { block() }

  override fun readPosition(): Duration = position

  override fun isSeekReady(): Boolean = platform.isReady

  override fun performSeek(
    position: Duration,
    accuracy: SeekAccuracy,
    onComplete: (landed: Duration) -> Unit,
  ) {
    platform.seek(position, accuracy, isWrapSeek, onComplete)
    if (isWrapSeek && throwOnWrapSeek) throw IllegalStateException("wrap seek failed")
  }

  override fun onPlay() {
    plays++
  }

  override fun onPause() {
    pauses++
  }

  override fun onRelease() {
    releases++
  }

  override fun onScrubbingChanged(scrubbing: Boolean) {
    this.scrubbing += scrubbing
  }

  override fun onShuttleChanged(shuttling: Boolean) {
    this.shuttling += shuttling
  }

  override fun shuttleBounds(): ClosedRange<Duration>? = shuttleSpan

  var heldInterval: Duration? = null
  var heldRedraws: Int = 0
    private set

  override fun heldRedrawInterval(): Duration? = heldInterval

  override fun redrawHeld() {
    heldRedraws++
  }

  fun resync(): Unit = syncHeldRedraw()

  override fun landingOf(target: Duration): Duration {
    val slot = slot ?: return target
    return slot * (target / slot).toInt()
  }

  override fun setComposition(
    request: SetCompositionRequest,
    callback: SetCompositionCallback,
  ): Cancellable {
    callback.onResult(SetCompositionResult.Superseded)
    return Cancellable { }
  }

  override fun onStepFrames(frames: Int) {
    steps += frames
  }

  override fun setVolume(volume: Float): Unit = Unit

  override fun setLoopRange(range: TimeRange?): Unit = Unit

  override fun setPlaybackRange(range: TimeRange?): Unit = Unit

  override fun setQualityPolicy(policy: PreviewQualityPolicy): Unit = Unit

  override fun setExportSpec(spec: ExportSpec): Unit = Unit

  fun becomeReady(duration: Duration) {
    setDuration(duration)
    setStatus(PlaybackStatus.Ready)
  }

  fun becomePreparing(): Unit = setStatus(PlaybackStatus.Preparing)

  fun fail(error: PlaybackError): Unit = setStatus(PlaybackStatus.Error(error))

  fun stall(stalled: Boolean): Unit = setStalled(stalled)

  fun reportExternal(playWhenReady: Boolean): Unit = reportExternalPlayWhenReady(playWhenReady)

  fun publishPreviewInfo(info: PreviewInfo): Unit = emitPreviewInfo(info)

  fun wrapTo(position: Duration): Unit = seekToWrap(position)

  fun push(position: Duration): Unit = emitPosition(position)

  fun jump(position: Duration): Unit = movePlayhead(position)

  val reported: Duration get() = reportedPosition
}

internal class RecordingListener : EngineListener {
  val states: MutableList<PlayerState> = mutableListOf()
  val events: MutableList<PlaybackEvent> = mutableListOf()
  val positions: MutableList<Duration> = mutableListOf()
  val previewInfo: MutableList<PreviewInfo> = mutableListOf()

  val seekCompletions: List<PlaybackEvent.SeekCompleted>
    get() = events.filterIsInstance<PlaybackEvent.SeekCompleted>()

  val externalChanges: List<PlaybackEvent.ExternalPlayWhenReadyChanged>
    get() = events.filterIsInstance<PlaybackEvent.ExternalPlayWhenReadyChanged>()

  override fun onStateChanged(state: PlayerState) {
    states += state
  }

  override fun onEvent(event: PlaybackEvent) {
    events += event
  }

  override fun onPosition(position: Duration) {
    positions += position
  }

  override fun onPreviewInfo(info: PreviewInfo) {
    previewInfo += info
  }

  var frameRedraws: Int = 0
    private set

  override fun onFrameRedrawn() {
    frameRedraws++
  }
}

package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.diagnostics.attachFailure
import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerConfig
import dev.jordond.filmstrip.player.PlayerEngineId
import dev.jordond.filmstrip.player.PlayerFeature
import dev.jordond.filmstrip.player.PlayerFeatures
import dev.jordond.filmstrip.player.PreviewFrameReadback
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import dev.jordond.filmstrip.webcodecs.internal.failure.webCodecsFailure
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserAudioPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.PreviewFrame
import dev.jordond.filmstrip.webcodecs.internal.preview.browserCanComposite
import dev.jordond.filmstrip.webcodecs.internal.preview.browserCanMonitorAudio
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

internal class BrowserPlayerEngine(
  parent: CoroutineScope,
  planner: BrowserPreviewPlanner,
  config: PlayerConfig,
  startAudio: suspend (graph: BrowserAudioPreview?, from: Duration) -> Unit = { graph, from ->
    graph?.start(from)
  },
  private val drawFirstFrame: suspend (preview: BrowserPreview, at: Duration) -> Boolean = { preview, at ->
    preview.frameAt(at) != null
  },
  readNeighbours: suspend (preview: BrowserPreview, source: MediaSource, ask: KeyAsk) -> SyncNeighbours? =
    { preview, source, ask -> preview.syncNeighbours(source, ask) },
  keyReadDeadline: Duration,
  private val drawShuttleFrame: suspend (preview: BrowserPreview, at: Duration) -> PreviewFrame? = { preview, at ->
    preview.frameAt(at)
  },
) : PlannedPlayerEngine<BrowserPreviewPlan>(parent, config.qualityPolicy, config.exportSpec, planner) {
  private val components = planner.components
  private var preview: BrowserPreview? = null
  private var audio: BrowserAudioPreview? = null
  private var clock: PreviewClock = MonotonicClock()

  private var volume = 1f
  private var loopRange: TimeRange? = null
  private var playbackRange: TimeRange? = null

  private val guard = WrapGuard()
  private var firstFrameOwed = false
  private var shuttling = false

  private var shuttleFrame: Pair<Duration, PreviewFrame>? = null

  private var appliedLoads = 0

  private val onVisibilityChanged: () -> Unit = { if (document.hidden) onPageHidden() }

  private val transport =
    BrowserTransport(
      scope = scope,
      guard = guard,
      startAudio = startAudio,
      preview = { preview },
      audio = { audio },
      clock = { clock },
      resolved = { plan?.resolved },
      position = ::readPosition,
      loopRange = { loopRange },
      playbackRange = { playbackRange },
      wrapTo = ::seekToWrap,
      setStatus = ::setStatus,
      setPlayWhenReady = ::setPlayWhenReady,
      reportExternalPlayWhenReady = ::reportExternalPlayWhenReady,
      emitEvent = ::emitEvent,
      fail = { broken, fallback -> fail(platformError(broken, fallback)) },
    )

  private val seeks =
    BrowserSeeks(
      scope = scope,
      guard = guard,
      transport = transport,
      preview = { preview },
      resolved = { plan?.resolved },
      clock = { clock },
      loopRange = { loopRange },
      isWrapSeek = { isWrapSeek },
      readNeighbours = readNeighbours,
      keyReadDeadline = keyReadDeadline,
      onBroken = { broken -> fail(platformError(broken, "The browser could not draw the frame at this position.")) },
    )

  /**
   * How many times the browser graph has been built or rebuilt.
   *
   * A structural edit costs a fresh compositor and a fresh decoder. A parameters-only edit and an
   * equal one cost nothing here, which is what this counts.
   */
  var platformLoads: Int = 0
    private set

  /**
   * Where the preview clock has the playhead, which is the time the next frame the surface asks for is drawn at.
   *
   * The same reading the position ticker takes while playback runs, apart from a seek in flight, where the ticker holds
   * the seek's target.
   */
  val clockPosition: Duration get() = readPosition()

  /**
   * Whether the preview clock is advancing the playhead.
   *
   * The audio branch reads false while the browser holds the graph suspended, even after the transport started it.
   */
  val clockRunning: Boolean get() = clock.isRunning

  /**
   * Whether a transport start has reached the clock and nothing has stopped it since.
   *
   * True while the browser holds the audio graph suspended, which is what separates it from [clockRunning].
   */
  val transportStarted: Boolean get() = transport.started

  override val id: PlayerEngineId = PlayerEngineId("filmstrip.webcodecs")

  override val features: PlayerFeatures =
    PlayerFeatures(
      buildSet {
        if (browserCanComposite()) {
          add(PlayerFeature.FrameReadback)
          add(PlayerFeature.LiveParameterRedraw)
          add(PlayerFeature.FrameStepping)
          add(PlayerFeature.Shuttle)
        }
        if (browserCanMonitorAudio()) add(PlayerFeature.AudioMonitoring)
      },
    )

  private val frames: BrowserFrameReadback =
    BrowserFrameReadback(
      scope = scope,
      preview = { preview },
      renderScale = { plan?.info?.renderScale ?: 1f },
      held = ::heldShuttleFrame,
    )

  override val readback: PreviewFrameReadback get() = frames

  /**
   * Reads a kept HDR grade's frame as the codes the export encodes, off the compositor the surface's frames come from.
   */
  val hdrReadback: HdrPreviewReadback get() = frames

  init {
    document.addEventListener(VISIBILITY_CHANGE, onVisibilityChanged)
  }

  override val isGraphStanding: Boolean get() = preview != null && !firstFrameOwed

  override fun readPosition(): Duration {
    val duration = plan?.resolved?.duration ?: return Duration.ZERO
    return clock.position.coerceAtLeast(Duration.ZERO).coerceAtMost(duration)
  }

  override fun isSeekReady(): Boolean = preview != null

  /**
   * Moves the playhead, which on this backend is the whole of a seek.
   *
   * Every seek is put to the guard, and a landing that waited through a rebuild, a failure or a release writes nothing,
   * since the chase has already answered for it.
   */
  override fun performSeek(
    position: Duration,
    accuracy: SeekAccuracy,
    onComplete: (landed: Duration) -> Unit,
  ) {
    seeks.seek(position, accuracy, onComplete)
  }

  override val shuttleRange: TimeRange? get() = playbackRange

  override val redrawsHeldFrames: Boolean get() = true

  override fun presentFrame(
    position: Duration,
    onPresented: (landed: Duration) -> Unit,
  ) {
    val drawnFor = appliedLoads
    seeks.present(position, drawShuttleFrame) { landed, frame ->
      shuttleFrame = frame?.takeIf { drawnFor == appliedLoads && shuttling }?.let { landed to it }
      onPresented(landed)
    }
  }

  override fun onShuttleChanged(shuttling: Boolean) {
    this.shuttling = shuttling
    shuttleFrame = null
    if (shuttling) preview?.flush()
    audio?.setVolume(audibleVolume())
  }

  private fun heldShuttleFrame(position: Duration): PreviewFrame? {
    val (landing, frame) = shuttleFrame ?: return null
    return frame.takeIf { plan?.resolved?.seekLandingOf(position) == landing }
  }

  private fun audibleVolume(): Float = if (shuttling) 0f else volume

  internal suspend fun awaitQuiet() {
    transport.awaitQuiet()
  }

  override fun onPlay() {
    transport.play()
  }

  override fun onPause() {
    transport.pause()
  }

  override fun onRelease() {
    document.removeEventListener(VISIBILITY_CHANGE, onVisibilityChanged)
    pending.supersede()
    seeks.invalidate()
    guard.reset()
    transport.pause()
    audio = null
    preview?.release()
    preview = null
  }

  override fun onStepFrames(frames: Int) {
    if (frames == 0) return
    val landing = plan?.resolved?.frameStepLanding(reportedPosition, frames) ?: return
    seekTo(landing, SeekAccuracy.Exact)
  }

  override fun setVolume(volume: Float) {
    this.volume = volume.coerceIn(0f, 1f)
    audio?.setVolume(audibleVolume())
  }

  override fun setLoopRange(range: TimeRange?) {
    if (range == loopRange) return
    loopRange = range
    guard.rangeChanged()
  }

  override fun setPlaybackRange(range: TimeRange?) {
    playbackRange = range
    range?.start?.takeIf { readPosition() < it }?.let { seekTo(it, SeekAccuracy.Exact) }
  }

  internal fun onAutoplayRefused() {
    transport.stopForPlatform()
  }

  internal fun onPageHidden() {
    transport.stopForPlatform()
  }

  override suspend fun apply(
    change: CompositionDiff,
    next: BrowserPreviewPlan,
    request: SetCompositionRequest,
  ): PlaybackError? {
    val current = reportedPosition
    guard.reset()
    shuttleFrame = null
    appliedLoads++
    val standing = preview
    val swapped =
      change == CompositionDiff.ParametersOnly &&
        standing != null &&
        standing.updateParameters(next.resolved, next.edit)
    val built = if (swapped) null else rebuild(next)

    loaded = request.composition
    plan = next
    setDuration(next.resolved.duration)
    emitPreviewInfo(next.info)
    val landing =
      request.startAt?.let(next.resolved::seekLandingOf)
        ?: built?.let { next.resolved.heldPosition(current, loopRange, isPlayWanted) }
    landing?.let { at ->
      if (swapped) {
        seeks.invalidate()
        guard.reset()
      }
      clock.moveTo(at)
      movePlayhead(at)
    }
    if (swapped) emitFrameRedrawn()

    preview?.takeIf { firstFrameOwed }?.let { firstFrameRefusal(it) }?.let { return it }
    setStatus(PlaybackStatus.Ready)
    when {
      request.playWhenReady -> {
        play()
      }
      transport.wantsPlayback && swapped && landing != null -> {
        transport.launchStart { landing }
      }
      transport.wantsPlayback && !transport.started && !transport.startPending -> {
        transport.launchStart { readPosition() }
      }
    }
    return null
  }

  private fun rebuild(next: BrowserPreviewPlan): BrowserPreview {
    platformLoads++
    transport.stop()
    setStatus(PlaybackStatus.Preparing)
    preview?.release()

    val built = next.resolved.toBrowserPreview(next.edit)
    preview = built
    firstFrameOwed = true
    audio =
      built.audio()?.also { graph ->
        graph.setVolume(audibleVolume())
        graph.onStateChanged { scope.launch { if (audio === graph) transport.onAudioStateChanged() } }
      }
    clock = audio?.let { graph -> AudioClock({ graph.position }, { graph.isRunning }) } ?: MonotonicClock()
    transport.clearEnd()
    seeks.invalidate()
    return built
  }

  private suspend fun firstFrameRefusal(target: BrowserPreview): PlaybackError? {
    val drawn =
      try {
        drawFirstFrame(target, readPosition())
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (
        @Suppress("TooGenericExceptionCaught") broken: Throwable,
      ) {
        return platformError(broken, "The browser could not draw this composition.")
      }

    if (!drawn) return PlaybackError.Underlying(null, NO_FIRST_FRAME)
    firstFrameOwed = false
    emitEvent(PlaybackEvent.FirstFrameRendered)
    return null
  }

  private fun platformError(
    broken: Throwable,
    fallback: String,
  ): PlaybackError =
    PlaybackError
      .Underlying(null, "$fallback ${broken.failureDetail()}")
      .also { components.attachFailure(it, webCodecsFailure(broken)) }

  override fun fail(error: PlaybackError) {
    seeks.invalidate()
    guard.reset()
    transport.clearEnd()
    setStatus(PlaybackStatus.Error(error))
    emitEvent(PlaybackEvent.Failed(error))
  }

  private companion object {
    const val VISIBILITY_CHANGE = "visibilitychange"
  }
}

internal const val NO_FIRST_FRAME = "The browser could not decode a frame of this composition."

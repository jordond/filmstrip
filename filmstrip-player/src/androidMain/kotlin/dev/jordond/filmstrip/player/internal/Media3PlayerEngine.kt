package dev.jordond.filmstrip.player.internal

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.transformer.CompositionPlayer
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.diagnostics.reportPlaybackRecovery
import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.effectsRevision
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media3.internal.bounds.Media3SyncReader
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.media3.internal.preview.Media3Preview
import dev.jordond.filmstrip.media3.internal.preview.toMedia3Preview
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.routeGrade
import dev.jordond.filmstrip.media3.internal.still.StillLimits
import dev.jordond.filmstrip.player.Media3ViewTarget
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerConfig
import dev.jordond.filmstrip.player.PlayerEngineId
import dev.jordond.filmstrip.player.PlayerFeatures
import dev.jordond.filmstrip.player.PreviewFrameReadback
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.player.runOnEngine
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.stillLimitAdjustments
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.time.Duration

@ExperimentalApi
internal class Media3PlayerEngine(
  parent: CoroutineScope,
  private val context: Context,
  private val planner: Media3PreviewPlanner,
  config: PlayerConfig,
  private val lower: (Media3PreviewPlan, Media3Route) -> Media3Preview = { plan, route ->
    plan.resolved.toMedia3Preview(plan.bounds, route)
  },
  private val keyReadDeadline: Duration,
  private val tunePlayer: CompositionPlayer.Builder.() -> Unit = {},
) : PlannedPlayerEngine<Media3PreviewPlan>(parent, config.qualityPolicy, config.exportSpec, planner),
  Media3ViewTarget {
  private val thread = HandlerThread(THREAD_NAME).apply { start() }
  private val handler = Handler(thread.looper)

  @Volatile
  private var preview: Media3Preview? = null
  private var volume = 1f

  private val scrubMode =
    Media3ScrubMode(handler, holdsOff = { seeks.playedSinceSeek }, onEnded = { heldPin.scrubEnded() }) {
      player?.setScrubbingModeEnabled(it)
    }

  private val guard = WrapGuard()

  private val redraws =
    Media3Redraws(
      scope = scope,
      handler = handler,
      playback = { player?.playbackLooper?.let(::Handler) },
      redraw = { player?.experimentalRedrawLastFrame() },
      paused = { player?.isPlaying != true },
      showsFrames = ::showsFrames,
      report = ::emitFrameRedrawn,
    )

  private val shutter = PreviewShutter(scope)

  private val loads = Media3GraphLoads(scope)

  internal val status: Media3StatusTracker =
    Media3StatusTracker(
      shutter = shutter,
      hasPreview = { preview != null },
      wrapsAtEnd = { running -> loops.wrapsAtEnd(running) },
      position = ::readPosition,
      duration = { plan?.resolved?.duration ?: Duration.ZERO },
      stopPlayer = ::onPause,
      setStatus = ::setStatus,
      setStalled = ::setStalled,
      setPlayWhenReady = ::setPlayWhenReady,
      reportExternalPlayWhenReady = ::reportExternalPlayWhenReady,
      emitEvent = { event ->
        if (event is PlaybackEvent.Ended) {
          pausedFrame.onEnded()
          drawLastSlotIfShort()
        }
        if (event is PlaybackEvent.FirstFrameRendered) leadResting()
        emitEvent(event)
      },
    )

  internal val surfaces: Media3SurfaceManager =
    Media3SurfaceManager(
      scope = scope,
      handler = handler,
      player = { player?.let(::CompositionPlayerOutput) },
      rendered = { plan?.resolved?.output?.size },
      graphUp = { status.graphUp },
      onDetached = ::onSurfaceDetached,
      drawnOnto = { status.surfaceRendered },
      represent = { surfaceLost -> scope.launch { seeks.represent(surfaceLost, ended = status.holdEnd()) } },
      onTargetMoved = ::surfaceLimitMoved,
      writerPinsBuffer = { host.route == Media3Route.TwoInput },
      onSurface = {
        host.frameRateVote.renew()
        scope.launch { recovery.resume() }
      },
    )

  private val pausedFrame: Media3PausedFrame =
    Media3PausedFrame(
      scope = scope,
      renderedUs = { status.renderedUs },
      isEnded = { status.isEnded },
      isPlayWanted = { isPlayWanted },
      landingOf = ::landingOf,
      firstSlotOf = { preview?.firstSlotOf(it) ?: it },
      replayed = { seeks.replayed() },
      duration = { plan?.resolved?.duration ?: Duration.ZERO },
      playhead = { seeks.position() },
      emitPosition = ::emitPosition,
    )

  private val heldPin =
    Media3HeldPin(
      player = { player },
      frameRate = { plan?.resolved?.frameRate },
      firstSlotOf = { preview?.firstSlotOf(it) ?: it },
      pinSlot = { at -> preview?.let { if (host.route == Media3Route.TwoInput) it.holdSlot(at) else it.pinSlot(at) } },
      drawn = pausedFrame::drawn,
    )

  internal val seeks: Media3SeekCoordinator =
    Media3SeekCoordinator(
      scope = scope,
      handler = handler,
      player = { player },
      playback = { player?.playbackLooper?.let(::Handler) },
      resolved = { plan?.resolved },
      guard = guard,
      platformPositionMs = { status.platformPositionMs },
      loopWrap = { loops.wrap() },
      showsFrames = ::showsFrames,
      scrubbing = { scrubMode.active },
      inScrubbingMode = { scrubMode.entered },
      enterScrubbingMode = scrubMode::enter,
      onIssued = {
        status.onSeekIssued()
        status.renderedUs = NO_FRAME
      },
      onRedirected = ::movePlayhead,
      firstSlotOf = { preview?.firstSlotOf(it) ?: it },
      shutterReferencesOf = { preview?.shutterReferencesOf(it).orEmpty() },
      hideFrames = { from, until, reseek -> preview?.hideFrames(from, until, reseek) == true },
      showFrames = { preview?.showFrames() },
      restsThroughReplay = { host.route == Media3Route.TwoInput },
      holdsLaterSlots = { slot ->
        host.route == Media3Route.TwoInput &&
          holdsLaterSlots(slot, plan?.resolved?.frameRate) { preview?.firstSlotOf(it) ?: it }
      },
      pin = heldPin,
      resting = pausedFrame::resting,
      restingAt = { at -> if (isPlayWanted) at else landingOf(at) },
      playWanted = { isPlayWanted },
      gate = { host.seekGate },
      onRepresented = ::onRepresented,
      nearestLanding = { position ->
        val reader = syncReader
        val resolved = plan?.resolved
        resolved?.nearestSeekLanding(position, keyReadDeadline) { source, ask -> reader.read(source, ask) }
          ?: NearestSeekLanding(resolved?.seekLandingOf(position) ?: position, onKey = false)
      },
    )

  private var syncReader = Media3SyncReader()

  private val loops: Media3LoopRangeController =
    Media3LoopRangeController(
      loads = loads,
      handler = handler,
      player = { player },
      resolved = { plan?.resolved },
      guard = guard,
      playhead = ::readPosition,
      recordPosition = { status.platformPositionMs = it },
      seekTo = { seekTo(it, SeekAccuracy.Exact) },
      seekToWrap = ::seekToWrap,
      pause = ::pause,
      onLooped = { range -> emitEvent(PlaybackEvent.RangeLooped(range)) },
      onRead = pausedFrame::onClockRead,
    )

  private val host: Media3PlayerHost =
    Media3PlayerHost(
      context = context,
      scope = scope,
      thread = thread,
      loads = loads,
      status = status,
      seeks = seeks,
      loops = loops,
      surfaces = surfaces,
      onFrame = {
        redraws.frameDrawn()
        pausedFrame.onFrame()
      },
      onBuilt = { scrubMode.carry() },
      onReleased = { },
      components = planner.components,
      onStream = { stream -> preview?.streamQueued(stream) },
      onPlaying = { preview?.playing(it) },
      waitsForNext = { preview?.waitsForNext(it) == true },
      onStillLimit = { emitEvent(PlaybackEvent.EffectsDegraded(it)) },
      tunePlayer = tunePlayer,
      absorbs = ::absorbsFrameTimeout,
    )

  internal val player: CompositionPlayer? get() = host.player

  private val recovery = Media3FrameTimeoutRecovery(surfaceShown = { surfaces.shown }, reload = ::reloadAfterTimeout)

  private val routes = PreviewRouteChoice(planner.routes) { surfaces.previewTarget }

  /**
   * Records the frames media3 hands the surface and the frames it drops, between a test's start and stop.
   *
   * It keeps nothing until it is started.
   */
  val frameLog: Media3FrameLog get() = host.frameLog

  /**
   * How many times the media3 graph has been built or rebuilt.
   *
   * `CompositionPlayer.setComposition` reconfigures the whole pipeline on every call, so this
   * counts a decoder reinitialization. A parameters-only edit and an equal one cost nothing here.
   */
  var platformLoads: Int = 0
    private set

  /**
   * What waits out the work queued on the player's and media3's playback threads and the callbacks it hopped onto
   * [scope].
   *
   * See [Media3CallbackFence] for what it covers and what it cannot.
   */
  val fence: Media3CallbackFence =
    Media3CallbackFence(
      scope = scope,
      handler = handler,
      playbackLooper = { player?.playbackLooper },
      seekInFlight = { seeks.target != null },
    )

  override val id: PlayerEngineId = PlayerEngineId("filmstrip.media3")

  /**
   * What watches for the occasions media3 does not report. Reachable so a test can raise one.
   */
  val interruptions = Media3Interruptions(context) { scope.launch { status.onInterrupted() } }

  override val features: PlayerFeatures = host.start { previewFeaturesOf(it, context) }

  override val readback: PreviewFrameReadback
    field =
    Media3FrameReadback(
      scope = scope,
      context = context,
      preview = { preview },
      renderScale = { plan?.info?.renderScale ?: 1f },
      revision = { loaded?.effectsRevision() ?: 0L },
      transfer = { plan?.resolved?.hdrTransfer },
      stillLimits =
        StillLimits { limit ->
          scope.launch { emitEvent(PlaybackEvent.EffectsDegraded(listOf(limit).stillLimitAdjustments())) }
        },
    )

  /**
   * Reads the preview on a kept HDR grade as the codes its export encodes.
   */
  val hdrReadback: HdrPreviewReadback get() = readback

  override val isGraphStanding: Boolean get() = preview != null && plan?.let(::routeHolds) != false

  override fun readPosition(): Duration = pausedFrame.position()

  override fun isSeekReady(): Boolean = preview != null && status.platformState != Player.STATE_IDLE

  override fun performSeek(
    position: Duration,
    accuracy: SeekAccuracy,
    onComplete: (landed: Duration) -> Unit,
  ) {
    redraws.seekIssued()
    status.clearEnd()
    seeks.seek(position, accuracy, wrap = isWrapSeek, onComplete)
  }

  override fun onPlay() {
    recovery.resume()
    status.clearEnd()
    val at = readPosition()
    val asked = seeks.seeksAsked
    handler.post { seeks.resume(at, asked) }
  }

  override fun onPause() {
    val at = readPosition()
    handler.post { seeks.pause(at) }
    pausedFrame.onPaused()
  }

  override val shuttleRange: TimeRange? get() = loops.playbackRange

  override val redrawsHeldFrames: Boolean get() = true

  override fun redrawHeld() {
    redraws.requestHeld()
  }

  private fun showsFrames(): Boolean = status.surfaceRendered && preview?.let { it.videoSequences > 0 } == true

  override fun onScrubbingChanged(scrubbing: Boolean) {
    scrubMode.scrubbingChanged(scrubbing)
  }

  override fun onShuttleChanged(shuttling: Boolean) {
    scrubMode.shuttlingChanged(shuttling)
  }

  private fun onRepresented() {
    handler.post { player?.experimentalRedrawLastFrame() }
    emitFrameRedrawn()
  }

  private fun drawLastSlotIfShort() {
    if (!showsFrames()) return
    val drawn = pausedFrame.drawn() ?: return
    val length = plan?.resolved?.duration ?: return
    if (drawn >= landingOf(length)) return
    scope.launch { seeks.represent(surfaceLost = false, ended = status.holdEnd()) }
  }

  private fun leadResting() {
    val standing = preview ?: return
    if (isPlayWanted) return
    val slot = landingOf(readPosition())
    if (standing.shutterReferencesOf(slot).isNotEmpty()) seeks.lead(slot)
  }

  private fun onSurfaceDetached() {
    redraws.surfaceDetached()
    status.onSurfaceDetached()
    seeks.framesStopped()
  }

  override val planBasis: Any? get() = true.takeIf { planner.sdrOnlySurface }

  private fun surfaceLimitMoved() {
    planner.sdrOnlySurface = surfaces.previewTarget?.showsSdrOnly == true
    planBasisChanged()
    val standing = plan ?: return
    if (pending.isOutstanding || preview == null || routeHolds(standing)) return
    rebuild(standing, null)?.let(::fail)
  }

  private fun routeHolds(next: Media3PreviewPlan): Boolean = routes.holds(next.resolved)

  internal val previewRoute: Media3Route get() = host.route

  override fun attachSurfaceView(view: SurfaceView) {
    runOnEngine { surfaces.attachSurfaceView(view) }
  }

  override fun attachTextureView(view: TextureView) {
    runOnEngine { surfaces.attachTextureView(view) }
  }

  override fun detachView(view: View) {
    runOnEngine { surfaces.detachTarget(view) }
  }

  override fun attachSurface(
    surface: Surface,
    size: Size,
  ): Cancellable {
    val target = SurfaceTarget(surface, size).also { runOnEngine { surfaces.attachSurface(it) } }
    return surfaceHandle(onEngineThread = { Looper.myLooper() === thread.looper }) { cleared ->
      runOnEngine { surfaces.detachTarget(target, cleared) }
    }
  }

  override fun observeStill(onStill: (Bitmap?) -> Unit): Cancellable = shutter.addListener(onStill)

  override fun onRelease() {
    pending.supersede()
    loops.stopMirror()
    seeks.cancel()
    syncReader.close()
    interruptions.dispose()
    readback.dispose()
    shutter.dispose()
    preview = null
    handler.post {
      surfaces.release()
      host.release()
    }
  }

  override fun onStepFrames(frames: Int) {
    if (frames == 0) return
    val current = plan ?: return

    val from = seeks.target ?: readPosition()
    val landing = current.resolved.frameStepLanding(from, frames) ?: return
    seekTo(landing, SeekAccuracy.Exact)
  }

  override fun setVolume(volume: Float) {
    val level = volume.coerceIn(0f, 1f)
    this.volume = level
    handler.post { player?.volume = level }
  }

  override fun setLoopRange(range: TimeRange?) {
    loops.setLoopRange(range)
  }

  override fun setPlaybackRange(range: TimeRange?) {
    loops.setPlaybackRange(range)
  }

  override suspend fun apply(
    change: CompositionDiff,
    next: Media3PreviewPlan,
    request: SetCompositionRequest,
  ): PlaybackError? {
    val hasGraph = preview != null && !status.playerErrored && !recovery.awaitingSurface && routeHolds(next)
    val cost = loadCostFor(change, hasGraph) { preview?.updateParameters(next.resolved, next.bounds) == true }
    when (cost) {
      LoadCost.Parameters -> {
        status.liftRefusal()
        guard.reset()
        redraws.requestChanged()
        request.startAt?.let { seekTo(it, SeekAccuracy.Exact) }
      }
      LoadCost.Rebuild -> {
        rebuild(next, request.startAt, request.playWhenReady)?.let { return it }
      }
      LoadCost.Nothing -> {}
    }

    loaded = request.composition
    plan = next
    syncReader.close()
    syncReader = Media3SyncReader()
    setDuration(next.resolved.duration)
    emitPreviewInfo(next.info)
    if (request.playWhenReady) {
      play()
    } else if (cost != LoadCost.Rebuild) {
      leadResting()
    }
    return null
  }

  private fun rebuild(
    next: Media3PreviewPlan,
    startAt: Duration?,
    plays: Boolean = false,
  ): PlaybackError? {
    val route = routes.of(next.resolved)
    routes.refusal(next.resolved)?.let { return PlaybackError.UnsupportedFormat(it) }
    val lowered =
      try {
        lower(next, route)
      } catch (refused: Media3LoweringFailure) {
        return refused.error.toPlaybackError()
      }

    platformLoads++
    recovery.reloaded()
    seeks.framesStopped()
    shutter.close(surfaces.previewTarget) { surfaces.fixBuffer(surfaces.previewTarget, next.resolved.output.size) }
    val load = loads.issue()
    status.reset()
    preview = lowered
    routes.built = route
    setStatus(PlaybackStatus.Preparing)

    val start =
      startAt?.let(next.resolved::seekLandingOf)
        ?: next.resolved.heldPosition(readPosition(), loops.loopRange, isPlayWanted)
    val mediaStart = lowered.firstSlotOf(start)
    val startMs = mediaStart.toMediaMs()
    val rested = seeks.rest(start, mediaStart)
    status.platformPositionMs = startMs
    guard.reset()
    emitPosition(start)
    val multipleInputs = lowered.videoSequences > 1
    val level = volume
    val grade = next.resolved.routeGrade
    handler.post {
      val pending = seeks.takePendingPlay()
      val wanted = host.player?.playWhenReady == true || pending
      val target =
        host.playerFor(
          multipleInputs,
          lowered.composition.hdrMode,
          route,
          grade,
          next.resolved.output.size,
          next.resolved.output.frameRate,
        )
      target.volume = level
      loads.handOver(load)
      val opensMs = seeks.open(target, start, mediaStart, wanted || plays, rested)
      target.setComposition(lowered.composition, opensMs)
      heldPin.start(target, wanted, start, mediaStart, scrubMode.active)
      target.prepare()
      lowered.playing(target.isPlaying)
    }
    return null
  }

  override fun fail(error: PlaybackError) {
    status.fail(error)
  }

  private fun absorbsFrameTimeout(error: PlaybackException): Boolean {
    if (plan == null || pending.isOutstanding || !recovery.absorbs(error)) return false
    planner.components.reportPlaybackRecovery(error.platformFailure(), loaded)
    return true
  }

  private fun reloadAfterTimeout() {
    val standing = plan ?: return
    rebuild(standing, null, isPlayWanted)?.let(::fail)
  }

  private companion object {
    const val THREAD_NAME = "filmstrip-player"
  }
}

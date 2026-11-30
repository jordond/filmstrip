package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.toPreviewComposition
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.MediaBytesFileFailure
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
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVPlayerLayer
import platform.AVFoundation.AVPlayerRateDidChangeNotification
import platform.AVFoundation.AVPlayerRateDidChangeReasonKey
import platform.AVFoundation.AVPlayerRateDidChangeReasonSetRateCalled
import platform.AVFoundation.AVVideoComposition
import platform.AVFoundation.audioMix
import platform.AVFoundation.currentTime
import platform.AVFoundation.pause
import platform.AVFoundation.rate
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
import platform.AVFoundation.setForwardPlaybackEndTime
import platform.AVFoundation.setMuted
import platform.AVFoundation.setVolume
import platform.AVFoundation.timebase
import platform.AVFoundation.videoComposition
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_queue_t
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

/**
 * The AVFoundation preview engine.
 *
 * Everything a frame goes through is the object an export of the same edit would run: one
 * `ResolvedComposition` lowered by [toPreviewComposition] into one `AVMutableComposition`, one
 * `AVVideoComposition` carrying one `CoreImageChain`, and an `AVPlayerItem` over both. Preview and export are not two
 * pipelines that agree, they are the same one.
 *
 * Seeking lives in [AvSeekCoordinator], the loop range in [AvLoopRangeController], the playhead and the transport in
 * [AvTransport], what AVFoundation reports about the item in [AvItemObservers], and which failures the caller hears
 * about in [AvItemFailures]. This class loads compositions and wires those together.
 *
 * Not thread safe, and neither is [BasePlayerEngine]. Every platform callback hops onto [scope]
 * before it touches anything here, and nothing here dispatches to the main queue: a host test drives
 * the engine from its own dispatcher and has no main run loop to pump.
 *
 * @param parent The scope this engine's own is a child of, on the dispatcher everything is
 *   confined to.
 * @param planner Lowers an edit the way an export of it would be lowered.
 * @param config How the player was built.
 * @param muted Silences the player's output without touching its volume. Audio still decodes and plays, nothing
 * reaches the speakers.
 * @param lower Builds the composition a plan plays through, throwing what the AVFoundation lowering throws.
 * @param itemOf Builds the item a lowered composition plays through.
 */
@OptIn(ExperimentalForeignApi::class)
internal class AvPlayerEngine(
  parent: CoroutineScope,
  planner: AvPreviewPlanner,
  config: PlayerConfig,
  private val muted: Boolean = false,
  private val lower: suspend (PreviewPlan) -> AvComposition = { it.resolved.toPreviewComposition() },
  private val itemOf: (AvComposition) -> AVPlayerItem = ::previewItem,
) : PlannedPlayerEngine<PreviewPlan>(parent, config.qualityPolicy, config.exportSpec, planner) {
  private val player = AVPlayer().apply { setMuted(muted) }

  /**
   * The queue AVFoundation calls the engine's time observers on, and the one a test posts to when staging a late one.
   */
  val callbackQueue: dispatch_queue_t = dispatch_queue_create("dev.jordond.filmstrip.player", null)
  private val observers: AvItemObservers =
    AvItemObservers(
      scope = scope,
      player = player,
      onChanged = ::onPlatformChanged,
      onReachedEnd = ::onReachedEnd,
      onFailedToPlayToEnd = { stopped, reason -> failures.stoppedShort(stopped, reason) },
      onStalled = { setStalled(true) },
      onFirstFrame = { emitEvent(PlaybackEvent.FirstFrameRendered) },
    )
  private val interruptions = AvInterruptions(player) { scope.launch { onInterrupted() } }
  private val rateChanges =
    AvNotificationObserver(AVPlayerRateDidChangeNotification, player) { notification ->
      val stopped = player.rate == 0f
      val reason = notification.userInfo?.get(AVPlayerRateDidChangeReasonKey) as? String
      val nativePause = stopped && reason == AVPlayerRateDidChangeReasonSetRateCalled && !transport.pausing
      scope.launch { onRateChanged(platformStopped = stopped && reason == null, nativePause) }
    }

  private var lowered: AvComposition? = null
  private var item: AVPlayerItem? = null
  private var reachedEnd = false
  private var playbackRange: TimeRange? = null

  // The load refused since the last one applied. The status reports it over anything the platform does until then.
  private var refusal: PlaybackError? = null

  private val drawFailure = AvDrawFailure(scope, current = { lowered }) { failPlayback(it) }
  private val wrapGuard = WrapGuard()

  // Halting the transport pauses the player, which raises a time control change that reads a failed item back here, so
  // only the first read may halt.
  private val failures =
    AvItemFailures(
      attached = { item },
      components = planner.components,
      onFailed = { failPlayback(it) },
      onFailedAgain = {
        seeks.abandon()
        setStatus(PlaybackStatus.Error(it))
      },
      onStoppedShort = { failPlayback(it) },
      onResumed = { onPlatformChanged() },
    )

  private val seeks: AvSeekCoordinator =
    AvSeekCoordinator(
      scope = scope,
      item = { item },
      resolved = { plan?.resolved },
      guard = wrapGuard,
      loopWrap = { loop.wrap() },
      playhead = { reportedPosition },
      onIssued = {
        reachedEnd = false
        failures.resumed()
        transport.cancelStopReading()
      },
      onLanded = { transport.onSeekLanded(it) },
    )

  /**
   * Waits out the seeks handed to the item and the callbacks AVFoundation has posted to the engine.
   */
  val fence: AvCallbackFence =
    AvCallbackFence(scope, callbackQueue, seeks, awaitStopReported = { transport.awaitStopReported() })

  private val loop: AvLoopRangeController =
    AvLoopRangeController(
      scope = scope,
      player = player,
      callbackQueue = callbackQueue,
      resolved = { plan?.resolved },
      guard = wrapGuard,
      onBoundary = { transport.onPlayhead(itemTime()) },
    )

  private val transport: AvTransport =
    AvTransport(
      scope = scope,
      player = player,
      interval = POSITION_INTERVAL,
      resolved = { plan?.resolved },
      seeks = seeks,
      loop = loop,
      guard = wrapGuard,
      itemTime = ::itemTime,
      itemEnd = { platformDuration },
      isSeekReady = ::isSeekReady,
      onSeekReady = { onSeekReady() },
      seekToWrap = { seekToWrap(it) },
      emitEvent = { emitEvent(it) },
      emitPosition = { emitPosition(it) },
      reportedPlayhead = { reportedPosition },
      settle = ::settlePause,
      rest = AvTimebaseRest(scope, timebase = { item?.timebase }, itemTime = ::itemTime),
    )

  /**
   * How many times the AVFoundation graph has been built or rebuilt.
   *
   * A structural edit costs a fresh `AVPlayerItem` and a decoder reinitialisation. A
   * parameters-only edit and an equal one cost nothing here, which is what this counts.
   */
  var platformLoads: Int = 0
    private set

  /**
   * The duration the player's own item reports, or null while AVFoundation has settled none.
   *
   * Read off the item rather than off the composition that was handed to it, so a cross check
   * against the resolved duration compares AVFoundation's own reading with filmstrip's rather than
   * comparing filmstrip's with itself. An item whose asset has not finished loading answers with an
   * indefinite time, which is no answer and reads as null.
   */
  val platformDuration: Duration?
    get() = item?.settledDuration()

  /**
   * The player the engine drives.
   *
   * A test stages a rate change by posting the notification the system posts, and the system scopes
   * that one to the player it came from, so a stage that used any other object would reach nothing.
   */
  val platformPlayer: AVPlayer get() = player

  override val id: PlayerEngineId = PlayerEngineId("filmstrip.avfoundation")

  // HdrPreview is left unclaimed: whether a grade survives to the panel is the display's answer,
  // and nothing here has measured it. A claimed feature that is not there reads as a frozen UI.
  override val features: PlayerFeatures =
    PlayerFeatures(
      setOf(
        PlayerFeature.FrameReadback,
        PlayerFeature.LiveParameterRedraw,
        PlayerFeature.FrameStepping,
        PlayerFeature.Shuttle,
      ),
    )

  override val readback: PreviewFrameReadback =
    AvFrameReadback(
      scope = scope,
      composition = { lowered },
      policy = { policy },
      renderScale = { plan?.info?.renderScale ?: 1f },
      frameRate = { plan?.resolved?.frameRate },
    )

  /**
   * Reads a kept HDR grade's frame as the codes the export encodes, rendered by the export's own reader output.
   */
  val hdrReadback: HdrPreviewReadback =
    AvHdrReadback(composition = { lowered }, frameRate = { plan?.resolved?.frameRate })

  override val nativePlayer: Any get() = player

  init {
    registerEngine(player, this)
    observers.observePlayer()
  }

  override val isGraphStanding: Boolean get() = lowered != null

  override fun readPosition(): Duration = transport.playhead

  override fun isSeekReady(): Boolean = item?.status == AVPlayerItemStatusReadyToPlay

  override fun performSeek(
    position: Duration,
    accuracy: SeekAccuracy,
    onComplete: (landed: Duration) -> Unit,
  ) {
    seeks.seek(position, accuracy, isWrapSeek, onComplete)
  }

  override val shuttleRange: TimeRange? get() = playbackRange

  override val redrawsHeldFrames: Boolean get() = true

  // AVFoundation draws a paused frame once and keeps it, and has no call that draws it again. Handing the item a copy
  // of the composition it already holds does, once for each copy, with the playhead where it was. A seek to the time
  // the item rests on draws nothing, and neither does handing it the same composition object. The copy carries the
  // same instructions, so the same chain draws it. A player that is running is left alone, since a new composition
  // under one stalls its render.
  override fun redrawHeld() {
    if (player.rate != 0f) return
    val held = item?.takeIf { it.status != AVPlayerItemStatusFailed } ?: return
    val copy = held.videoComposition?.mutableCopy() as? AVVideoComposition ?: return
    held.videoComposition = copy
  }

  // Lands between the frame showing and the playhead, so the playhead reported is the frame AVFoundation settled on.
  override fun presentFrame(
    position: Duration,
    onPresented: (landed: Duration) -> Unit,
  ) {
    val bounds = shuttleBounds()
    val rate = plan?.resolved?.frameRate
    val tolerance =
      if (bounds == null || rate == null) {
        SeekTolerance.Exact
      } else {
        shuttleToleranceOf(position, reportedPosition, outputSlotTime(1, rate), bounds)
      }
    seeks.present(position, tolerance, onPresented)
  }

  override fun onShuttleChanged(shuttling: Boolean) {
    player.setMuted(shuttling || muted)
  }

  // A frame a shuttle presented lands anywhere its tolerance allows and reports the slot that time rounds to. Past the
  // middle of a slot that is the next one, while the clock a play starts from is still the earlier slot's. Before a
  // play, that slot is presented exactly, so a play from it never reads behind the slot reported.
  private fun settleBeforePlay() {
    val resolved = plan?.resolved ?: return
    if (seeks.inFlight) return
    val clock = itemTime()
    val slot = resolved.seekLandingOf(clock)
    if (slot <= clock + SETTLE_SLACK || slot != reportedPosition) return
    seeks.present(slot, SeekTolerance.Exact) { }
  }

  override fun onPlay() {
    // A failed status is terminal for the item, so only a new load can play. The status read reports it if that read
    // hasn't landed yet.
    if (item?.status == AVPlayerItemStatusFailed) return
    reachedEnd = false
    failures.resumed()
    settleBeforePlay()
    transport.play()
  }

  override fun onPause() {
    transport.pausePlayer()
    transport.stop(settle = true)
  }

  // Moves the picture of a pause on to [slot], the slot its clock rounds to, unless that slot is past the playback range
  // or the loop range playing, where the pause stays on the picture it stopped on.
  private fun settlePause(slot: Duration): Boolean {
    val rate = plan?.resolved?.frameRate ?: return false
    val rangeEnd = playbackRange?.endExclusive
    if (rangeEnd != null && slot >= rangeEnd) return false
    val wrap = loop.wrap()
    if (wrap != null && slot > outputSlotTime(wrap.lastSlot, rate)) return false
    seeks.present(slot, SeekTolerance.Exact) { }
    return true
  }

  override fun onRelease() {
    registerEngine(player, null)
    pending.supersede()
    transport.release()
    loop.dispose()
    interruptions.dispose()
    rateChanges.dispose()
    val released = lowered
    detachItem()
    observers.dispose()
    transport.pausePlayer()
    player.replaceCurrentItemWithPlayerItem(null)
    released?.discard()
  }

  override fun onStepFrames(frames: Int) {
    if (frames == 0 || item == null) return
    val landing = plan?.resolved?.frameStepLanding(reportedPosition, frames) ?: return
    // Not stepByCount. Measured on the macOS host, one step from 300 ms at 30 fps put the item at 550 ms rather than on
    // the next output frame.
    seekTo(landing, SeekAccuracy.Exact)
  }

  override fun setVolume(volume: Float) {
    player.setVolume(volume.coerceIn(0f, 1f))
  }

  override fun setLoopRange(range: TimeRange?) {
    loop.set(range)
  }

  override fun setPlaybackRange(range: TimeRange?) {
    playbackRange = range
    val target = item ?: return
    target.setForwardPlaybackEndTime((range?.endExclusive ?: Duration.ZERO).toCMTime())
    range?.start?.takeIf { readPosition() < it }?.let { seekTo(it, SeekAccuracy.Exact) }
  }

  /**
   * Watches [layer] for the moment it starts showing this player's pixels.
   *
   * A surface calls this with the layer it draws into, and [PlaybackEvent.FirstFrameRendered] is emitted off it.
   */
  fun attachSurfaceLayer(layer: AVPlayerLayer) {
    scope.launch { observeSurfaceLayer(layer) }
  }

  /**
   * Stops watching [layer], leaving a layer another surface has since attached alone.
   */
  fun detachSurfaceLayer(layer: AVPlayerLayer) {
    scope.launch { if (observers.surfaceLayer == layer) observeSurfaceLayer(null) }
  }

  private fun observeSurfaceLayer(layer: AVPlayerLayer?) {
    observers.observeLayer(layer)
    onPlatformChanged()
  }

  override suspend fun apply(
    change: CompositionDiff,
    next: PreviewPlan,
    request: SetCompositionRequest,
  ): PlaybackError? {
    wrapGuard.reset()
    drawFailure.clear()
    // A failed status is terminal for the item, so an edit over one rebuilds whatever it changed.
    val swappable =
      change == CompositionDiff.ParametersOnly &&
        item?.status != AVPlayerItemStatusFailed &&
        lowered?.takesParametersOf(next.resolved) == true
    if (swappable) {
      // Reassigning videoComposition on a playing item stalls the render, so the parameters reach
      // the frames through the chain the item already holds. An edit leaving the copy path can still
      // move the frame, since a transcode holds it to the encoder's size, and that takes a rebuild.
      val mix = lowered?.audioMix
      lowered?.updateParameters(next.resolved)
      // Standing taps took the new gains and audio effects in place. Without taps the gains are ramps in a new mix.
      if (lowered?.audioMix != mix) item?.audioMix = lowered?.audioMix
      failures.resumed()
    }
    // Lowering suspends while the item it replaces plays on, so the playhead is read once the new one is ready.
    val fresh = if (swappable) null else lowerOrError(next).let { (av, error) -> av ?: return error }
    val current = reportedPosition
    if (fresh != null) attach(fresh)

    refusal = null
    loaded = request.composition
    plan = next
    loop.arm()
    setDuration(next.resolved.duration)
    emitPreviewInfo(next.info)
    val held = if (swappable) null else next.resolved.heldPosition(current, loop.range, isPlayWanted)
    val start = request.startAt?.let(next.resolved::seekLandingOf) ?: held
    // A swapped item plays on where it was. A fresh one starts at zero and is sent to the held playhead, and neither
    // that start nor the load's seek landing reports itself, so the jump is reported here.
    if (start != null) {
      item?.let { seeks.start(it, next.resolved, start, SeekAccuracy.Exact, wrap = false) { } }
      transport.jumpTo(start)
      movePlayhead(start)
    }
    onPlatformChanged()
    // A failure halts the transport and leaves the play standing, so this load is what starts it again.
    val starts = request.playWhenReady || (isPlayWanted && !transport.isPlaying)
    if (swappable) {
      // A running player draws its next frame through the chain. A paused one keeps the frame it drew, so it is asked
      // for again, unless it is about to run.
      if (!starts) redrawHeld()
      emitFrameRedrawn()
    }
    if (starts) play()
    return null
  }

  /**
   * Lowers [next] to a fresh composition off the main thread, leaving the item already attached where it was.
   *
   * @return the composition, or why AVFoundation could not build it.
   */
  private suspend fun lowerOrError(next: PreviewPlan): Pair<AvComposition?, PlaybackError?> =
    try {
      withContext(Dispatchers.IO) { lower(next) } to null
    } catch (refused: AvLoweringFailure) {
      null to FilmstripError.InvalidComposition(refused.reason).toPlaybackError()
    } catch (failure: MediaBytesFileFailure) {
      null to FilmstripError.SourceUnreadable(failure.source, failure.message).toPlaybackError()
    }

  /**
   * Builds a fresh item over [av] and hands it to the player.
   *
   * Never a mutation of the `AVMutableComposition` the player is already holding. Inserting a time
   * range into one under a live item is undefined.
   */
  private fun attach(av: AvComposition) {
    platformLoads++
    setStatus(PlaybackStatus.Preparing)
    val replaced = lowered
    detachItem()

    val fresh = itemOf(av)

    lowered = av
    drawFailure.watch(av)
    item = fresh
    reachedEnd = false
    observers.observeItem(fresh)
    player.replaceCurrentItemWithPlayerItem(fresh)
    replaced?.discard()
  }

  /**
   * Re-reads every platform property the snapshot is built from.
   *
   * Nothing is decoded from a notification, so the same read answers a status change, a buffer
   * change and a transport change alike, and two notifications landing together read as one.
   */
  private fun onPlatformChanged() {
    val refused = refusal ?: failures.stoppedShortError
    val target = item
    if (target == null) {
      setStatus(refused?.let { PlaybackStatus.Error(it) } ?: PlaybackStatus.Idle)
      return
    }

    setStalled(target.isStalled() || player.isWaitingOnData())
    val broken = drawFailure.error
    when {
      broken != null -> {
        setStatus(PlaybackStatus.Error(broken))
      }
      target.status == AVPlayerItemStatusFailed -> {
        failures.statusFailed(target)
      }
      refused != null -> {
        setStatus(PlaybackStatus.Error(refused))
      }
      target.status == AVPlayerItemStatusReadyToPlay -> {
        setStatus(if (reachedEnd) PlaybackStatus.Ended else PlaybackStatus.Ready)
      }
      else -> {
        setStatus(PlaybackStatus.Preparing)
      }
    }

    transport.follow(target)
    observers.reportFirstFrame(target)
  }

  private fun onReachedEnd() {
    if (transport.wrapsAtEnd()) return
    reachedEnd = true
    transport.stop()
    val duration = plan?.resolved?.duration ?: Duration.ZERO
    val end = endReached(duration)
    if (!seeks.inFlight) {
      transport.jumpTo(end)
      emitPosition(end)
    }
    if (refusal == null) setStatus(PlaybackStatus.Ended)
    setPlayWhenReady(false)
    emitEvent(PlaybackEvent.Ended(end, duration))
  }

  /**
   * Where the playhead reads once the item has played to its end, which is [duration] and never past it.
   *
   * AVFoundation's limit: the item's clock counts in ticks of the media timescale and stops on the tick nearest the end
   * of the edit, short of it or past it. Only an end the playback range put before the end of the edit is read off the
   * clock.
   */
  private fun endReached(duration: Duration): Duration {
    val rangeEnd = playbackRange?.endExclusive
    return if (rangeEnd != null && rangeEnd < duration) minOf(readPosition(), duration) else duration
  }

  // A pause made on the native player under playback the engine started stops the transport first and is reported
  // second, the way an interruption is.
  private fun onRateChanged(
    platformStopped: Boolean,
    nativePause: Boolean,
  ) {
    if (transport.onRateChanged(platformStopped, nativePause)) reportExternalPlayWhenReady(false)
  }

  /**
   * Reacts to an occasion outside filmstrip that took playback away.
   *
   * The transport is stopped first and the change reported second, so a listener that reads the
   * player back on the event sees it already paused.
   */
  private fun onInterrupted() {
    transport.pausePlayer()
    transport.stop()
    reportExternalPlayWhenReady(false)
  }

  /**
   * Reports a refused load, leaving the transport and any item still attached running as they were.
   *
   * The status stays on [error] until a load is applied, and a play made before the refusal carries over to that load.
   */
  override fun fail(error: PlaybackError) {
    refusal = error
    setStatus(PlaybackStatus.Error(error))
    emitEvent(PlaybackEvent.Failed(error))
  }

  /**
   * Reports [error] as the reason playback stopped and halts the transport.
   *
   * A failed item answers no seek it was holding after this, so its seeks are abandoned. An item still attached after a
   * draw failure is left to answer them. A play stays wanted through this, and the next load applied starts it again.
   * An item that only stopped short plays on from a later play or seek.
   */
  private fun failPlayback(error: PlaybackError) {
    seeks.abandon()
    wrapGuard.reset()
    transport.halt()
    setStatus(PlaybackStatus.Error(error))
    emitEvent(PlaybackEvent.Failed(error))
  }

  private fun detachItem() {
    observers.detachItem()
    item = null
    failures.clear()
    lowered = null
    seeks.abandon()
    transport.cancelStopReading()
  }

  private fun itemTime(): Duration = item?.currentTime()?.toDuration() ?: Duration.ZERO

  private companion object {
    // The rate BasePlayerEngine's ticker reads at, so the playhead it reports is at most one check behind the item.
    val POSITION_INTERVAL = 16.milliseconds

    // How far a reading of the item's clock can come back short of the slot it sits on, through a Double of seconds.
    val SETTLE_SLACK = 1.microseconds
  }
}

package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.diagnostics.report
import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotTime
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration

internal class FfmpegPlayerEngine(
  parent: CoroutineScope,
  private val planner: FfmpegPreviewPlanner,
  config: PlayerConfig,
  private val audio: AudioOutput?,
  private val beforeNearestLanding: suspend () -> Unit = {},
) : PlannedPlayerEngine<PreviewPlan>(parent, config.qualityPolicy, config.exportSpec, planner) {
  private var position: Duration = Duration.ZERO
  private var presented: PreviewFrame? = null

  internal val presentedAt: Duration? get() = presented?.position
  private var firstFrameEmitted = false
  private var redrawOwed = false
  private var shuttling = false

  private val seekStarts = mutableListOf<Job>()

  private val wanted = MutableStateFlow(false)

  private val engineAudio: EngineAudio? =
    audio?.let { output ->
      EngineAudio(output) { message ->
        planner.components.report("filmstrip.ffmpeg", JAVA_SOUND_NO_LINE, mapOf("message" to message))
      }
    }

  @Volatile
  private var monitors = false

  private var warming: Job? = null

  private val ends =
    FfmpegRangeEnd(
      presented = { presented },
      position = { position },
      moveTo = { position = it },
      redirected = ::movePlayhead,
      wanted = wanted,
      startPump = ::startPump,
      seekToWrap = ::seekToWrap,
      looped = { emitEvent(PlaybackEvent.RangeLooped(it)) },
      finish = ::finish,
    )

  private val pump =
    FfmpegPump(
      scope = scope,
      planner = planner,
      plan = { plan },
      composition = { loaded },
      wanted = wanted,
      ends = ends,
      show = ::show,
      fail = ::fail,
      failProcess = ::failProcess,
      audio = engineAudio,
    )

  /**
   * How many times a pump has been lowered and spawned for a newly set composition.
   *
   * A parameter change is a new graph here, so it counts. Setting an equal composition does not.
   */
  var platformLoads: Int = 0
    private set

  override val id: PlayerEngineId = PlayerEngineId("filmstrip.ffmpeg")

  override val features: PlayerFeatures
    get() =
      PlayerFeatures(
        buildSet {
          add(PlayerFeature.FrameReadback)
          add(PlayerFeature.FrameStepping)
          add(PlayerFeature.Shuttle)
          if (monitors) add(PlayerFeature.AudioMonitoring)
        },
      )

  /**
   * Null. There is no desktop player object: the frames arrive on a pipe and a surface draws them
   * through [readback].
   */

  private val frames: FfmpegFrameReadback =
    FfmpegFrameReadback(
      scope = scope,
      planner = planner,
      plan = { plan },
      composition = { loaded },
      presented = { presented },
      snap = ::snap,
    )

  override val readback: PreviewFrameReadback get() = frames

  /**
   * Reads a kept HDR grade's frame as the codes the export encodes, out of a pump of its own.
   */
  val hdrReadback: HdrPreviewReadback get() = frames

  override val isGraphStanding: Boolean get() = plan != null

  override fun readPosition(): Duration = position

  override fun isSeekReady(): Boolean = plan != null

  override fun performSeek(
    position: Duration,
    accuracy: SeekAccuracy,
    onComplete: (landed: Duration) -> Unit,
  ) {
    val target = snap(position)
    ends.seekIssued(wrap = isWrapSeek, onComplete = onComplete)
    seekStarts.removeAll { it.isCompleted }
    seekStarts +=
      scope.launch {
        val landing =
          when (accuracy) {
            SeekAccuracy.Nearest -> nearestLanding(target)
            else -> target
          }
        this@FfmpegPlayerEngine.position = landing
        startPump(landing, onComplete)
      }
  }

  private suspend fun nearestLanding(target: Duration): Duration {
    beforeNearestLanding()
    val resolved = plan?.resolved ?: return target
    return resolved.nearestSeekLanding(target) { source, ask -> planner.syncNeighbours(source, ask) }.time
  }

  override fun presentFrame(
    position: Duration,
    onPresented: (landed: Duration) -> Unit,
  ) {
    val at = snap(position)
    seekStarts.removeAll { it.isCompleted }
    seekStarts +=
      scope.launch {
        when (val rendered = frames.renderSlot(at)) {
          is SlotRender.Shown -> {
            if (!shuttling) return@launch
            show(rendered.frame)
            onPresented(rendered.frame.position)
          }
          is SlotRender.Failed -> {
            if (shuttling) fail(rendered.error)
          }
        }
      }
  }

  override fun onShuttleChanged(shuttling: Boolean) {
    this.shuttling = shuttling
    if (!shuttling) return
    wanted.value = false
    pump.stop()
  }

  override fun onPlay() {
    wanted.value = true
    if (plan != null && (!pump.isRunning || (monitors && !pump.isAudible))) startPump(replayFrom(), null)
  }

  override fun onPause() {
    wanted.value = false
  }

  override fun onRelease() {
    pending.supersede()
    ends.dropLanding()
    wanted.value = false
    pump.stop()
    engineAudio?.close()
    presented = null
  }

  /**
   * Suspends until every seek handed over has opened its pump, no pump is running and every replaced pump has finished.
   *
   * Everything a seek or a pump was going to report has been reported once this returns. A seek a pump hands over while
   * this waits, the way a loop wrap or a landing that releases the next seek does, is waited for too. A pump parked on
   * a pause never finishes, so this only returns once playback has ended, failed or been stopped. See
   * [FfmpegPump.awaitIdle].
   */
  suspend fun awaitIdle() {
    while (true) {
      awaitSeekStarts()
      pump.awaitIdle()
      if (seekStarts.none { !it.isCompleted }) return
    }
  }

  /**
   * Suspends until every seek handed over has opened its pump, every replaced pump has finished and the current one
   * has finished or parked on a pause.
   *
   * Nothing a seek or a pump was going to report while playback is paused is still on its way once this returns. A
   * seek a pump hands over while this waits is waited for too. See [FfmpegPump.awaitQuiet].
   */
  suspend fun awaitQuiet() {
    while (true) {
      awaitSeekStarts()
      pump.awaitQuiet()
      if (seekStarts.none { !it.isCompleted }) return
    }
  }

  private suspend fun awaitSeekStarts() {
    while (true) {
      seekStarts.removeAll { it.isCompleted }
      val start = seekStarts.firstOrNull() ?: return
      start.join()
    }
  }

  /**
   * Suspends until every pump a seek, stop or load replaced has finished, leaving the current one running.
   *
   * See [FfmpegPump.awaitRetired].
   */
  suspend fun awaitRetired() {
    pump.awaitRetired()
  }

  override fun onStepFrames(frames: Int) {
    if (frames == 0) return
    val target = plan?.resolved?.frameStepLanding(position, frames) ?: return
    seekTo(target, SeekAccuracy.Exact)
  }

  /**
   * Sets the level the sound device plays a preview at, from 0 for silence to 1 for the mix as the export writes it.
   *
   * It applies to the audio read from here on, and does nothing on a machine with no sound device.
   */
  override fun setVolume(volume: Float) {
    engineAudio?.volume = volume.coerceIn(0f, 1f)
  }

  override fun setLoopRange(range: TimeRange?) {
    ends.setLoopRange(range)
  }

  override fun setPlaybackRange(range: TimeRange?) {
    ends.playbackRange = range
    range?.start?.takeIf { position < it }?.let { seekTo(it, SeekAccuracy.Exact) }
  }

  /**
   * Applies one lowered plan and puts a pump on it.
   *
   * A parameter change is a new graph, so it costs a respawn either way. What it does not cost is
   * the timeline: nothing goes back through [PlaybackStatus.Preparing], so the preview redraws where it stood rather
   * than restarting, on the slot the playhead lands on past the range or not. It clears a failure as it applies, back
   * to Ready over a frame already shown and to Preparing over none. A structural edit holds the playhead where
   * [heldPosition] places it. Either way playback that was wanted stays wanted on the new pump.
   */
  override suspend fun apply(
    change: CompositionDiff,
    next: PreviewPlan,
    request: SetCompositionRequest,
  ): PlaybackError? {
    monitors = audio != null && withContext(Dispatchers.IO) { audio.opens() } && planner.hasPreviewAudio()
    val parametersOnly = change == CompositionDiff.ParametersOnly && plan != null
    platformLoads++
    loaded = request.composition
    plan = next
    setDuration(next.resolved.duration)
    emitPreviewInfo(next.info)

    redrawOwed = parametersOnly
    if (!parametersOnly) {
      firstFrameEmitted = false
      setStatus(PlaybackStatus.Preparing)
    } else if (isFailed) {
      setStatus(if (presented != null) PlaybackStatus.Ready else PlaybackStatus.Preparing)
    }

    val start = request.startAt
    position =
      when {
        start != null -> snap(start)
        parametersOnly -> snap(position)
        else -> next.resolved.heldPosition(position, ends.loopRange, isPlayWanted)
      }
    ends.reset()
    if (!parametersOnly) warmKeys(next, position)
    startPump(position, null)
    if (request.playWhenReady) play()
    return null
  }

  private fun warmKeys(
    next: PreviewPlan,
    at: Duration,
  ) {
    warming?.cancel()
    val ask = next.resolved.keyWarmAsk(at, KEY_WARM_REACH) ?: return
    warming = scope.launch { planner.readKeys(ask.source, ask.ask) }
  }

  private fun startPump(
    from: Duration,
    onLanded: ((Duration) -> Unit)?,
  ) {
    ends.hold(onLanded)
    pump.start(from, audible = wanted.value && monitors)
  }

  private fun show(frame: PreviewFrame) {
    presented = frame
    position = frame.position
    setStatus(PlaybackStatus.Ready)
    emitPosition(frame.position)
    if (redrawOwed) {
      redrawOwed = false
      emitFrameRedrawn()
    }
    if (firstFrameEmitted) return
    firstFrameEmitted = true
    emitEvent(PlaybackEvent.FirstFrameRendered)
  }

  private fun finish(landed: Boolean) {
    val current = plan ?: return
    if (!wanted.value) {
      if (!landed) {
        position = position.coerceAtMost(current.resolved.duration)
        setStatus(PlaybackStatus.Ready)
        ends.settleLanding()
      }
      return
    }

    ends.settleLanding()
    position = ends.playbackRange?.endExclusive ?: current.resolved.duration
    wanted.value = false
    setStatus(PlaybackStatus.Ended)
    setPlayWhenReady(false)
    emitPosition(position)
    emitEvent(PlaybackEvent.Ended(position, current.resolved.duration))
  }

  private fun failProcess(error: PlaybackError) {
    ends.settleLanding()
    fail(error)
  }

  private fun snap(at: Duration): Duration = plan?.resolved?.seekLandingOf(at) ?: Duration.ZERO

  private fun replayFrom(): Duration {
    val rate = plan?.frameRate ?: return Duration.ZERO
    val slot = ends.playbackRange?.let { lastSlotOf(it, rate) } ?: return snap(position)
    return snap(position.coerceAtMost(outputSlotTime(slot, rate)))
  }

  override fun fail(error: PlaybackError) {
    setStatus(PlaybackStatus.Error(error))
    emitEvent(PlaybackEvent.Failed(error))
  }
}

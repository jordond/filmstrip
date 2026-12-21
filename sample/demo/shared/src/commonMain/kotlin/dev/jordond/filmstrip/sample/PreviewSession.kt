package dev.jordond.filmstrip.sample

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerConfig
import dev.jordond.filmstrip.player.PlayerFeature
import dev.jordond.filmstrip.player.PlayerState
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.VideoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@Stable
public class PreviewSession internal constructor(
  private val filmstrip: Filmstrip,
  private val scope: CoroutineScope,
  private val recorder: DiagnosticsRecorder,
  private val composition: () -> Composition?,
  private val spec: () -> ExportSpec,
  private val duration: () -> Duration,
  private val frameRate: () -> FrameRate?,
) {
  var positionSeconds: Float by mutableStateOf(0f)
    internal set
  var playing: Boolean by mutableStateOf(false)
    private set

  var player: VideoPlayer? by mutableStateOf(null)
    private set

  var playerStatus: PlaybackStatus by mutableStateOf(PlaybackStatus.Idle)
    private set

  var previewError: PlaybackError? by mutableStateOf(null)
    private set

  var previewOutput: Size? by mutableStateOf(null)
    private set

  var monitorVolume: Float by mutableStateOf(1f)
    private set

  var canMonitor: Boolean by mutableStateOf(false)
    private set

  private var loopingState: Boolean by mutableStateOf(true)

  var looping: Boolean
    get() = loopingState
    set(value) {
      loopingState = value
      applyLoopRange()
    }

  private var previewCapState: Int? by mutableStateOf(null)

  var previewCap: Int?
    get() = previewCapState
    set(value) {
      if (value == previewCapState) return
      previewCapState = value
      if (player == null) return
      val at = positionSeconds
      start()
      seekTo(at)
    }

  private var clockJob: Job? = null
  private var previewJobs: List<Job> = emptyList()
  private var reloadJob: Job? = null

  private val durationSeconds: Float
    get() = duration().inWholeMilliseconds / 1000f

  fun playerConfig(): PlayerConfig =
    PlayerConfig(
      qualityPolicy = previewCap?.let(PreviewQualityPolicy::CapHeight) ?: PreviewQualityPolicy.Full,
      exportSpec = spec(),
    )

  fun start() {
    val composition = composition() ?: return
    stop()

    val opened = filmstrip.preview(composition, playerConfig())
    player = opened
    opened.setVolume(monitorVolume)
    recorder.record("player.opened", "duration" to duration().toString())
    observe(opened)
    applyLoopRange()
  }

  fun stop() {
    reloadJob?.cancel()
    reloadJob = null
    previewJobs.forEach { it.cancel() }
    previewJobs = emptyList()

    player?.let { open ->
      open.close()
      recorder.record("player.closed")
    }
    player = null
    playerStatus = PlaybackStatus.Idle
    previewError = null
    previewOutput = null
    playing = false
    stopClock()
  }

  fun togglePlay() {
    if (playing) pause() else play()
  }

  fun play() {
    val open = player
    if (open == null) {
      startLocalClock()
      return
    }

    recorder.record("player.play", "playWhenReady" to "true")
    open.play()
  }

  fun pause() {
    val open = player
    if (open == null) {
      stopClock()
      return
    }

    recorder.record("player.pause", "playWhenReady" to "false")
    open.pause()
  }

  fun seekTo(seconds: Float) {
    val target = seconds.coerceIn(0f, durationSeconds)
    positionSeconds = target
    player?.seekTo(target.asSeconds())
  }

  fun beginScrub() {
    player?.beginScrub()
  }

  fun endScrub() {
    player?.endScrub()
  }

  fun changeMonitorVolume(volume: Float) {
    val level = volume.coerceIn(0f, 1f)
    monitorVolume = level
    recorder.record("player.setVolume", "volume" to level.toString())
    player?.setVolume(level)
  }

  val canShuttle: Boolean
    get() = player?.features?.supports(PlayerFeature.Shuttle) == true

  fun beginShuttle(rate: Float) {
    val open = player ?: return
    recorder.record("player.beginShuttle", "rate" to rate.toString())
    open.beginShuttle(rate)
  }

  fun endShuttle() {
    val open = player ?: return
    recorder.record("player.endShuttle")
    open.endShuttle()
  }

  fun stepFrames(frames: Int) {
    val open = player
    if (open != null && open.features.supports(PlayerFeature.FrameStepping)) {
      open.stepFrames(frames)
      return
    }

    val fps = frameRate() ?: FrameRate.of(DEFAULT_FRAME_RATE)
    seekTo(positionSeconds + (frames.toDouble() / fps.toDouble()).toFloat())
  }

  private fun observe(open: VideoPlayer) {
    previewJobs =
      listOf(
        scope.launch { open.events.collect(::onPlaybackEvent) },
        scope.launch { open.state.collect(::onPlayerState) },
        scope.launch { snapshotFlow { spec() }.collect(open::setExportSpec) },
        scope.launch {
          open.previewInfo.collect { info ->
            previewOutput = info.outputSize.takeIf { it.width > 0 && it.height > 0 }
          }
        },
        scope.launch {
          open.positionFlow(POSITION_TICK).collect { position ->
            val bound = (open.state.value.duration ?: duration()).inWholeMilliseconds / 1000f
            positionSeconds = (position.inWholeMilliseconds / 1000f).coerceIn(0f, bound)
          }
        },
      )
  }

  private fun onPlayerState(snapshot: PlayerState) {
    playing = snapshot.playWhenReady
    canMonitor = player?.features?.supports(PlayerFeature.AudioMonitoring) == true
    previewError = (snapshot.status as? PlaybackStatus.Error)?.error

    if (snapshot.status == playerStatus) return
    playerStatus = snapshot.status
    recorder.record(
      label = "player.status",
      "status" to snapshot.status.label(),
      "playWhenReady" to snapshot.playWhenReady.toString(),
    )
  }

  private fun onPlaybackEvent(event: PlaybackEvent) {
    val wanted = player?.state?.value?.playWhenReady
    recorder.record(event.label(), event.detail() + ("playWhenReady" to wanted.toString()))
  }

  internal fun reload() {
    val open = player ?: return
    reloadJob?.cancel()
    reloadJob =
      scope.launch {
        delay(RELOAD_DEBOUNCE_MILLIS)
        val composition = composition() ?: return@launch
        val result = open.setComposition(composition)
        if (result is SetCompositionResult.Failure) {
          recorder.record("player.loadFailed", "error" to result.error.message)
        }
        applyLoopRange()
      }
  }

  private fun applyLoopRange() {
    val open = player ?: return
    val end = duration()
    open.setLoopRange(if (loopingState && end > Duration.ZERO) TimeRange(Duration.ZERO, end) else null)
  }

  private fun startLocalClock() {
    if (playing || durationSeconds <= 0f) return
    playing = true
    clockJob =
      scope.launch {
        while (isActive) {
          delay(TICK_MILLIS)
          val next = positionSeconds + TICK_SECONDS
          val end = durationSeconds
          positionSeconds =
            when {
              next < end -> {
                next
              }
              loopingState -> {
                0f
              }
              else -> {
                playing = false
                end
              }
            }
          if (!playing) break
        }
      }
  }

  private fun stopClock() {
    clockJob?.cancel()
    clockJob = null
    playing = false
  }

  private companion object {
    const val TICK_MILLIS = 33L
    const val TICK_SECONDS = 0.033f
    const val RELOAD_DEBOUNCE_MILLIS = 150L
    const val DEFAULT_FRAME_RATE = 30

    val POSITION_TICK = 33.milliseconds
  }
}

private fun PlaybackStatus.label(): String =
  when (this) {
    is PlaybackStatus.Error -> "Error(${error::class.simpleName ?: "unknown"})"
    else -> this::class.simpleName ?: "unknown"
  }

private fun PlaybackEvent.label(): String =
  when (this) {
    is PlaybackEvent.Ended -> "player.ended"
    is PlaybackEvent.SeekCompleted -> "player.seeked"
    PlaybackEvent.FirstFrameRendered -> "player.firstFrame"
    is PlaybackEvent.RangeLooped -> "player.looped"
    is PlaybackEvent.ShuttleReachedEdge -> "player.shuttleEdge"
    is PlaybackEvent.Failed -> "player.failed"
    is PlaybackEvent.ExternalPlayWhenReadyChanged -> "player.external"
    is PlaybackEvent.EffectsDegraded -> "player.effectsDegraded"
    is PlaybackEvent.QualityDegraded -> "player.qualityDegraded"
    else -> "player.event"
  }

private fun PlaybackEvent.detail(): Map<String, String> =
  when (this) {
    is PlaybackEvent.Ended -> {
      mapOf("at" to finalPosition.toString(), "duration" to duration.toString())
    }
    is PlaybackEvent.SeekCompleted -> {
      mapOf("at" to position.toString())
    }
    PlaybackEvent.FirstFrameRendered -> {
      emptyMap()
    }
    is PlaybackEvent.RangeLooped -> {
      mapOf("range" to range.toString())
    }
    is PlaybackEvent.ShuttleReachedEdge -> {
      mapOf("edge" to edge.name, "at" to position.toString())
    }
    is PlaybackEvent.Failed -> {
      mapOf("error" to (error::class.simpleName ?: "unknown"), "message" to error.message)
    }
    is PlaybackEvent.ExternalPlayWhenReadyChanged -> {
      mapOf("wanted" to playWhenReady.toString())
    }
    is PlaybackEvent.EffectsDegraded -> {
      adjustments
        .groupBy({ it.kind.toString() }, { it.message })
        .mapValues { (_, messages) -> messages.joinToString(" | ") }
    }
    is PlaybackEvent.QualityDegraded -> {
      mapOf("message" to message)
    }
    else -> {
      emptyMap()
    }
  }

package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.diff
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerEngineId
import dev.jordond.filmstrip.player.PlayerFeature
import dev.jordond.filmstrip.player.PlayerFeatures
import dev.jordond.filmstrip.player.PreviewFrameReadback
import dev.jordond.filmstrip.player.PreviewInfo
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.ReadbackFrame
import dev.jordond.filmstrip.player.ReadbackResult
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionCallback
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.internal.BasePlayerEngine
import dev.jordond.filmstrip.player.internal.heldPosition
import dev.jordond.filmstrip.player.internal.loopWrapOf
import dev.jordond.filmstrip.player.internal.shuttleBoundsOf
import dev.jordond.filmstrip.player.previewFrameReadback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal class ContractFakeEngine(
  parent: CoroutineScope,
  private val seekLatency: Duration = SEEK_LATENCY,
  private val refuses: () -> Boolean = { false },
) : BasePlayerEngine(parent) {
  var platformLoads: Int = 0
    private set

  var platformDuration: Duration? = null
    private set

  private var loaded: Composition? = null
  private var playhead: Duration = Duration.ZERO
  private var loopRange: TimeRange? = null
  private var playbackRange: TimeRange? = null
  private var transport: Job? = null
  private var isLanding = false
  private var ended = false

  override val id: PlayerEngineId = PlayerEngineId("filmstrip.contract-fake")

  override val features: PlayerFeatures =
    PlayerFeatures(setOf(PlayerFeature.FrameReadback, PlayerFeature.LiveParameterRedraw, PlayerFeature.Shuttle))

  override val readback: PreviewFrameReadback =
    previewFrameReadback { position, callback ->
      callback.onReadback(
        loaded?.let { ReadbackResult.Success(frameOf(it, position)) }
          ?: ReadbackResult.Failure(PlaybackError.SourceUnreadable("No composition is loaded.")),
      )
      Cancellable { }
    }

  override fun setComposition(
    request: SetCompositionRequest,
    callback: SetCompositionCallback,
  ): Cancellable {
    if (isReleased) {
      callback.onResult(SetCompositionResult.Superseded)
      return Cancellable { }
    }
    if (request.composition == FAKE_UNREADABLE || refuses()) {
      val error = PlaybackError.SourceUnreadable("The fake reads nothing from this composition.")
      setStatus(PlaybackStatus.Error(error))
      emitEvent(PlaybackEvent.Failed(error))
      callback.onResult(SetCompositionResult.Failure(error))
      return Cancellable { }
    }

    val change = diff(loaded, request.composition)
    val duration = request.composition.duration ?: UNTRIMMED_DURATION

    if (change == CompositionDiff.Structural) {
      platformLoads++
      setStatus(PlaybackStatus.Preparing)
    }

    loaded = request.composition
    platformDuration = layDown(request.composition)
    request.startAt?.let { playhead = it }

    if (change != CompositionDiff.Equal) {
      if (request.startAt == null && change == CompositionDiff.Structural) {
        playhead = heldPosition(playhead, duration, FrameRate.of(FAKE_FRAME_RATE), loopRange, isPlayWanted)
      }
      emitPosition(playhead)
      setDuration(duration)
      emitPreviewInfo(PREVIEW_INFO)
      setStatus(PlaybackStatus.Ready)
      if (change == CompositionDiff.ParametersOnly) emitFrameRedrawn() else emitEvent(PlaybackEvent.FirstFrameRendered)
    }

    if (request.playWhenReady) play()
    callback.onResult(SetCompositionResult.Success(duration))
    return Cancellable { }
  }

  override fun readPosition(): Duration = playhead

  override fun isSeekReady(): Boolean = loaded != null

  override fun performSeek(
    position: Duration,
    accuracy: SeekAccuracy,
    onComplete: (landed: Duration) -> Unit,
  ) {
    isLanding = true
    scope.launch {
      delay(seekLatency)
      playhead = landingOf(position)
      isLanding = false
      leaveEnd()
      onComplete(playhead)
    }
  }

  override fun landingOf(target: Duration): Duration {
    val last = (outputSlotOf(platformDuration ?: Duration.ZERO, FrameRate.of(FAKE_FRAME_RATE)) - 1).coerceAtLeast(0)
    return outputSlotTime(
      outputSlotOf(target, FrameRate.of(FAKE_FRAME_RATE)).coerceIn(0, last),
      FrameRate.of(FAKE_FRAME_RATE),
    )
  }

  override fun onPlay() {
    leaveEnd()
    if (transport?.isActive == true) return
    transport =
      scope.launch {
        while (true) {
          delay(FRAME)
          if (!isLanding) advance()
        }
      }
  }

  override fun onPause() {
    transport?.cancel()
    transport = null
  }

  override fun onRelease(): Unit = Unit

  override fun onStepFrames(frames: Int): Unit = Unit

  override fun setVolume(volume: Float): Unit = Unit

  override fun setLoopRange(range: TimeRange?) {
    loopRange = range
  }

  override fun setPlaybackRange(range: TimeRange?) {
    playbackRange = range
  }

  override fun shuttleBounds(): ClosedRange<Duration>? =
    platformDuration?.let { shuttleBoundsOf(it, FrameRate.of(FAKE_FRAME_RATE), playbackRange) }

  override fun setQualityPolicy(policy: PreviewQualityPolicy): Unit = Unit

  override fun setExportSpec(spec: ExportSpec): Unit = Unit

  private fun advance() {
    val length = platformDuration ?: return
    val next = outputSlotOf(playhead, FrameRate.of(FAKE_FRAME_RATE)) + 1
    val range = loopRange
    val wrap = range?.let { loopWrapOf(it, length, FrameRate.of(FAKE_FRAME_RATE)) }
    when {
      range != null && wrap != null && next > wrap.lastSlot -> {
        seekToWrap(outputSlotTime(wrap.firstSlot, FrameRate.of(FAKE_FRAME_RATE)))
        emitEvent(PlaybackEvent.RangeLooped(range))
      }
      next >= outputSlotOf(length, FrameRate.of(FAKE_FRAME_RATE)) -> {
        end(length)
      }
      else -> {
        playhead = outputSlotTime(next, FrameRate.of(FAKE_FRAME_RATE))
      }
    }
  }

  private fun end(length: Duration) {
    ended = true
    playhead = length
    onPause()
    setStatus(PlaybackStatus.Ended)
    setPlayWhenReady(false)
    emitPosition(playhead)
    emitEvent(PlaybackEvent.Ended(playhead, length))
  }

  private fun leaveEnd() {
    if (!ended) return
    ended = false
    setStatus(PlaybackStatus.Ready)
  }

  suspend fun awaitQuiet() {
    val launched = checkNotNull(scope.coroutineContext[Job])
    do {
      val running = launched.children.toList()
      running.joinAll()
    } while (running.isNotEmpty())
  }

  fun raise() {
    reportExternalPlayWhenReady(false)
    onPause()
  }

  private fun layDown(composition: Composition): Duration {
    if (composition.tracks.isEmpty()) return Duration.ZERO
    return composition.tracks
      .filterNot { it.looping }
      .maxOfOrNull { track ->
        track.clips.fold(track.start) { at, clip ->
          val from = clip.trim?.start ?: Duration.ZERO
          at + outputLengthOf(from, from + (clip.trim?.duration ?: UNTRIMMED_DURATION), clip.speed)
        }
      } ?: UNTRIMMED_DURATION
  }

  private fun frameOf(
    composition: Composition,
    position: Duration,
  ): ReadbackFrame {
    val channel = if (composition.effects.isEmpty()) LIT_CHANNEL else DARK_CHANNEL
    return ReadbackFrame(byteArrayOf(channel, channel, channel, -1), Size(1, 1), position, ColorSpace.Bt709, 1f)
  }

  private companion object {
    const val LIT_CHANNEL: Byte = 100
    const val DARK_CHANNEL: Byte = 20

    val SEEK_LATENCY = 5.milliseconds

    val FRAME = 1.seconds / FAKE_FRAME_RATE

    val UNTRIMMED_DURATION = 30.seconds

    val PREVIEW_INFO =
      PreviewInfo(
        outputSize = Size(1280, 720),
        renderScale = 1f,
        parity = EffectParity.Exact,
        parityNotes = emptyList(),
        fidelity = emptyList(),
        inertNotices = emptyList(),
      )
  }
}

internal const val FAKE_FRAME_RATE: Int = 30

internal val FAKE_UNREADABLE: Composition =
  Composition(tracks = listOf(Track(listOf(Clip(MediaSource.ofPath("unreadable.mp4"))))))

internal class FakeEngineUnderTest(
  scope: CoroutineScope,
  refuses: () -> Boolean = { false },
) : EngineUnderTest {
  override val engine: ContractFakeEngine = ContractFakeEngine(scope, refuses = refuses)

  override val platformLoads: Int get() = engine.platformLoads

  override val platformDuration: Duration? get() = engine.platformDuration

  override suspend fun awaitQuiet() {
    engine.awaitQuiet()
  }

  override fun stage(interruption: Interruption): Unit = engine.raise()
}

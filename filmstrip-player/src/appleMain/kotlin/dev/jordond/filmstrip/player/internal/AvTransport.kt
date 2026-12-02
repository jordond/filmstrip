package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerTimeControlStatusPaused
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.timeControlStatus
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

@OptIn(ExperimentalForeignApi::class)
internal class AvTransport(
  private val scope: CoroutineScope,
  private val player: AVPlayer,
  private val interval: Duration,
  private val resolved: () -> ResolvedComposition?,
  private val seeks: AvSeekCoordinator,
  private val loop: AvLoopRangeController,
  private val guard: WrapGuard,
  private val itemTime: () -> Duration,
  private val itemEnd: () -> Duration?,
  private val isSeekReady: () -> Boolean,
  private val onSeekReady: () -> Unit,
  private val seekToWrap: (Duration) -> Unit,
  private val emitEvent: (PlaybackEvent) -> Unit,
  private val emitPosition: (Duration) -> Unit,
  private val reportedPlayhead: () -> Duration,
  private val settle: (Duration) -> Boolean,
  private val rest: ClockRest,
) {
  private var playing = false
  private var outsidePlayback = false

  private var platformStopped = false

  private val stopDue = MutableStateFlow(false)

  private var settleDue = false
  private val wrapTick = PositionTicker(scope, interval, read = itemTime, emit = ::onTick)

  val isPlaying: Boolean get() = playing

  var playhead: Duration = Duration.ZERO
    private set

  suspend fun awaitStopReported() {
    stopDue.first { !it }
  }

  fun play() {
    playing = true
    outsidePlayback = false
    dropStop()
    player.play()
    wrapTick.start()
  }

  var pausing: Boolean = false
    private set

  fun pausePlayer() {
    pausing = true
    try {
      player.pause()
    } finally {
      pausing = false
    }
  }

  fun onRateChanged(
    platformStopped: Boolean,
    nativePause: Boolean,
  ): Boolean {
    this.platformStopped = platformStopped
    if (!nativePause || !playing) return false
    if (player.timeControlStatus != AVPlayerTimeControlStatusPaused) return false
    stop()
    return true
  }

  fun jumpTo(position: Duration) {
    dropStop()
    playhead = position
  }

  fun onSeekLanded(landed: Duration) {
    playhead = landed
  }

  fun cancelStopReading() {
    dropStop()
  }

  fun follow(target: AVPlayerItem) {
    if (playing) return
    val advancing =
      target.status != AVPlayerItemStatusFailed && player.timeControlStatus != AVPlayerTimeControlStatusPaused
    if (advancing == outsidePlayback) return
    if (!advancing) {
      if (!platformStopped || !atItemEnd() || !wrapsAtEnd()) stop()
      return
    }
    outsidePlayback = true
    dropStop()
    wrapTick.start()
  }

  fun stop(settle: Boolean = false) {
    if (!playing && !outsidePlayback) return
    onPlayhead(itemTime())
    playing = false
    outsidePlayback = false
    wrapTick.stop()
    if (seeks.inFlight) return
    settleDue = settle
    stopDue.value = true
    rest.await(::onRest)
  }

  fun halt() {
    pausePlayer()
    playing = false
    outsidePlayback = false
    dropStop()
    wrapTick.stop()
  }

  fun release() {
    playing = false
    outsidePlayback = false
    wrapTick.stop()
    dropStop()
  }

  private fun onRest(position: Duration) {
    val next = if (settleDue) slotAhead(position) else null
    settleDue = false
    if (isSeekReady()) playhead = if (next != null && settle(next)) next else position
    stopDue.value = false
    emitPosition(playhead)
  }

  private fun dropStop() {
    rest.cancel()
    settleDue = false
    stopDue.value = false
  }

  fun onPlayhead(position: Duration) {
    onSeekReady()
    if (seeks.inFlight || !isSeekReady()) return
    if (wrapDue(position)) wrapLoop() else playhead = position
  }

  fun wrapsAtEnd(): Boolean {
    if (loop.wrap() == null) return false
    if (!playing && !(outsidePlayback && platformStopped)) return true
    onPlayhead(itemTime())
    player.play()
    return true
  }

  private fun onTick(position: Duration) {
    onPlayhead(position)
    if (outsidePlayback) emitPosition(reportedPlayhead())
  }

  private fun slotAhead(position: Duration): Duration? {
    val landing = resolved()?.seekLandingOf(position) ?: return null
    return landing.takeIf { it > position + CLOCK_SLACK }
  }

  private fun atItemEnd(): Boolean {
    val end = itemEnd() ?: return false
    return itemTime() + CLOCK_SLACK >= end
  }

  private fun wrapDue(position: Duration): Boolean {
    if (!isSeekReady()) return false
    val wrap = loop.wrap() ?: return false
    return position + CLOCK_SLACK >= wrap.at && guard.mayWrap(running = playing || outsidePlayback)
  }

  private fun wrapLoop() {
    val range = loop.range ?: return
    val wrap = loop.wrap() ?: return
    val landing = outputSlotTime(wrap.firstSlot, resolved()?.frameRate ?: return)
    seekToWrap(landing)
    emitEvent(PlaybackEvent.RangeLooped(range))
  }

  private companion object {
    val CLOCK_SLACK = 1.microseconds
  }
}

package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.currentTime
import platform.AVFoundation.seekToTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalForeignApi::class)
internal class AvSeekCoordinator(
  private val scope: CoroutineScope,
  private val item: () -> AVPlayerItem?,
  private val resolved: () -> ResolvedComposition?,
  private val guard: WrapGuard,
  private val boundary: AvCallbackBoundary,
  private val loopWrap: () -> LoopWrap?,
  private val playhead: () -> Duration,
  private val onIssued: () -> Unit,
  private val onLanded: (Duration) -> Unit,
) {
  private var latestSeek = 0
  private var ledger = 0
  private val unanswered = MutableStateFlow(0)

  var inFlight: Boolean = false
    private set

  val unansweredSeeks: Int get() = unanswered.value

  var countedSeeks: Int = 0
    private set

  fun seek(
    position: Duration,
    accuracy: SeekAccuracy,
    wrap: Boolean,
    onComplete: (landed: Duration) -> Unit,
  ) {
    val target = item()
    val loaded = resolved()
    if (target == null || loaded == null) {
      finish(position, onComplete)
      return
    }
    start(target, loaded, position, accuracy, wrap, onComplete)
  }

  fun present(
    position: Duration,
    tolerance: SeekTolerance,
    onComplete: (landed: Duration) -> Unit,
  ) {
    val target = item()
    val loaded = resolved()
    if (target == null || loaded == null) {
      finish(position, onComplete)
      return
    }
    begin(target, loaded, position, tolerance, wrap = false, onComplete)
  }

  fun start(
    target: AVPlayerItem,
    resolved: ResolvedComposition,
    position: Duration,
    accuracy: SeekAccuracy,
    wrap: Boolean,
    onComplete: (landed: Duration) -> Unit,
  ) {
    begin(target, resolved, position, accuracy.tolerance(), wrap, onComplete)
  }

  private fun begin(
    target: AVPlayerItem,
    resolved: ResolvedComposition,
    position: Duration,
    tolerance: SeekTolerance,
    wrap: Boolean,
    onComplete: (landed: Duration) -> Unit,
  ) {
    onIssued()
    inFlight = true
    guard.seekIssued(wrap)
    issue(target, resolved, position, tolerance, counted(onComplete))
  }

  fun abandon() {
    val target = item()
    if (target != null && target.status != AVPlayerItemStatusFailed) return
    inFlight = false
    latestSeek++
    ledger++
    unanswered.value = 0
  }

  suspend fun awaitAnswered() {
    unanswered.first { it == 0 }
  }

  private fun counted(onComplete: (landed: Duration) -> Unit): (landed: Duration) -> Unit {
    val entry = ledger
    countedSeeks++
    unanswered.value += 1
    return { landed ->
      if (entry == ledger) unanswered.value -= 1
      onComplete(landed)
    }
  }

  private fun issue(
    target: AVPlayerItem,
    resolved: ResolvedComposition,
    position: Duration,
    tolerance: SeekTolerance,
    onComplete: (landed: Duration) -> Unit,
  ) {
    val seek = ++latestSeek
    val exact = tolerance.isExact
    val landing = resolved.seekLandingOf(position)
    target.seekToTime(
      time = (if (exact) landing else position).toCMTime(),
      toleranceBefore = tolerance.before.toCMTime(),
      toleranceAfter = tolerance.after.toCMTime(),
    ) { finished ->
      val reported =
        boundary.guard {
          val landed =
            when {
              !finished -> position
              exact -> landing
              else -> resolved.seekLandingOf(target.currentTime().toDuration())
            }
          scope.launch { land(seek, finished, landed, onComplete) }
        }
      if (!reported) scope.launch { land(seek, false, position, onComplete) }
    }
  }

  private fun land(
    seek: Int,
    finished: Boolean,
    landed: Duration,
    onComplete: (landed: Duration) -> Unit,
  ) {
    if (seek != latestSeek) {
      onComplete(playhead())
      return
    }
    val redirect = guard.seekLanded(if (finished) loopWrap() else null)
    if (redirect != null) {
      val target = item()
      val loaded = resolved()
      if (target != null && loaded != null) {
        issue(target, loaded, outputSlotTime(redirect, loaded.frameRate), SeekTolerance.Exact, onComplete)
        return
      }
      guard.reset()
    }
    finish(landed, onComplete)
  }

  private fun finish(
    landed: Duration,
    onComplete: (landed: Duration) -> Unit,
  ) {
    inFlight = false
    onLanded(landed)
    onComplete(landed)
  }
}

internal data class SeekTolerance(
  val before: Duration,
  val after: Duration,
) {
  val isExact: Boolean get() = before == Duration.ZERO && after == Duration.ZERO

  companion object {
    val Exact: SeekTolerance = SeekTolerance(Duration.ZERO, Duration.ZERO)
  }
}

private fun SeekAccuracy.tolerance(): SeekTolerance =
  when (this) {
    SeekAccuracy.Exact -> SeekTolerance.Exact
    SeekAccuracy.Nearest -> SeekTolerance(NEAREST_SEEK_TOLERANCE, NEAREST_SEEK_TOLERANCE)
  }

internal fun shuttleToleranceOf(
  position: Duration,
  showing: Duration,
  frame: Duration,
  bounds: ClosedRange<Duration>,
): SeekTolerance {
  if (position <= bounds.start || position >= bounds.endInclusive) return SeekTolerance.Exact
  val room = ((position - showing).absoluteValue - frame).coerceIn(Duration.ZERO, SHUTTLE_SEEK_TOLERANCE)
  return if (position > showing) SeekTolerance(room, Duration.ZERO) else SeekTolerance(Duration.ZERO, room)
}

internal val SHUTTLE_SEEK_TOLERANCE: Duration = 250.milliseconds

internal val NEAREST_SEEK_TOLERANCE: Duration = 250.milliseconds

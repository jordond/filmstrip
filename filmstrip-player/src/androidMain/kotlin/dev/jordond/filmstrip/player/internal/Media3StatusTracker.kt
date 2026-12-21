package dev.jordond.filmstrip.player.internal

import androidx.media3.common.C
import androidx.media3.common.Player
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import kotlin.concurrent.Volatile
import kotlin.time.Duration

internal class Media3StatusTracker(
  private val shutter: PreviewShutter,
  private val hasPreview: () -> Boolean,
  private val wrapsAtEnd: (running: Boolean) -> Boolean,
  private val position: () -> Duration,
  private val duration: () -> Duration,
  private val stopPlayer: () -> Unit,
  private val setStatus: (PlaybackStatus) -> Unit,
  private val setStalled: (Boolean) -> Unit,
  private val setPlayWhenReady: (Boolean) -> Unit,
  private val reportExternalPlayWhenReady: (Boolean) -> Unit,
  private val emitEvent: (PlaybackEvent) -> Unit,
) {
  @Volatile
  var platformState: Int = Player.STATE_IDLE
    private set

  @Volatile
  var platformPositionMs: Long = 0

  @Volatile
  var platformDurationMs: Long = C.TIME_UNSET
    private set

  @Volatile
  var renderedUs: Long = NO_FRAME

  @Volatile
  var graphUp = false
    private set

  var playerErrored = false
    private set

  private var presentable = false

  @Volatile
  var surfaceRendered = false
    private set
  private var ended = false
  private var endReported = false

  private var endHeld = false
  private var firstFrameEmitted = false
  private var failure: PlaybackError? = null

  fun onPlatformState(
    state: Int,
    durationMs: Long,
    running: Boolean,
  ) {
    platformState = state
    platformDurationMs = durationMs

    if (state == Player.STATE_ENDED && wrapsAtEnd(running)) return

    when (state) {
      Player.STATE_READY -> {
        presentable = true
        graphUp = true
        if (!endHeld) ended = false
      }
      Player.STATE_ENDED -> {
        ended = true
      }
    }

    setStalled(state == Player.STATE_BUFFERING)
    publishStatus()
    reportFirstFrame()

    if (state == Player.STATE_ENDED && !endReported) {
      endReported = true
      setPlayWhenReady(false)
      emitEvent(PlaybackEvent.Ended(position(), duration()))
    }
  }

  fun onPlayWhenReadyChanged(
    playWhenReady: Boolean,
    reason: Int,
  ) {
    when {
      reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> Unit
      reachedEndOfMedia(reason) -> setPlayWhenReady(playWhenReady)
      isInterruption(reason) -> reportExternalPlayWhenReady(playWhenReady)
      else -> setPlayWhenReady(playWhenReady)
    }
  }

  fun onRenderedFirstFrame() {
    surfaceRendered = true
    reportFirstFrame()
  }

  fun onSurfaceDetached() {
    renderedUs = NO_FRAME
    surfaceRendered = false
    firstFrameEmitted = false
    shutter.reveal()
  }

  val isEnded: Boolean get() = ended

  fun clearEnd() {
    endHeld = false
    ended = false
    endReported = false
  }

  fun holdEnd(): Boolean {
    endHeld = ended
    return endHeld
  }

  fun onSeekIssued() {
    if (!endHeld) clearEnd()
  }

  fun liftRefusal() {
    failure = null
    publishStatus()
  }

  fun reset() {
    renderedUs = NO_FRAME
    graphUp = false
    failure = null
    playerErrored = false
    presentable = false
    endHeld = false
    ended = false
    endReported = false
    firstFrameEmitted = false
  }

  fun onPlayerError(error: PlaybackError) {
    playerErrored = true
    graphUp = false
    fail(error)
  }

  fun fail(error: PlaybackError) {
    failure = error
    shutter.reveal()
    publishStatus()
    emitEvent(PlaybackEvent.Failed(error))
  }

  fun onInterrupted() {
    stopPlayer()
    reportExternalPlayWhenReady(false)
  }

  private fun publishStatus() {
    val error = failure
    setStatus(
      when {
        error != null -> PlaybackStatus.Error(error)
        ended -> PlaybackStatus.Ended
        presentable -> PlaybackStatus.Ready
        hasPreview() -> PlaybackStatus.Preparing
        else -> PlaybackStatus.Idle
      },
    )
  }

  private fun reportFirstFrame() {
    if (firstFrameEmitted || !surfaceRendered || !presentable) return
    firstFrameEmitted = true
    shutter.reveal()
    emitEvent(PlaybackEvent.FirstFrameRendered)
  }
}

internal const val NO_FRAME = Long.MIN_VALUE

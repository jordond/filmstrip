package dev.jordond.filmstrip.player.internal

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import dev.jordond.filmstrip.diagnostics.attachFailure
import dev.jordond.filmstrip.export.EngineComponents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@ExperimentalApi
internal class Media3PlayerListener(
  private val generation: Int,
  private val standingGeneration: () -> Int,
  private val player: () -> Player?,
  private val scope: CoroutineScope,
  private val loads: Media3GraphLoads,
  private val status: Media3StatusTracker,
  private val seeks: Media3SeekCoordinator,
  private val loops: Media3LoopRangeController,
  private val components: EngineComponents,
  private val absorbs: (PlaybackException) -> Boolean = { false },
) : Player.Listener {
  override fun onPlaybackStateChanged(playbackState: Int) {
    val standing = player()
    val position = standing?.currentPosition ?: 0
    val duration = standing?.duration ?: C.TIME_UNSET
    val running = standing?.playWhenReady == true
    followTransport(running, playbackState)
    report {
      loops.read(position, running)
      status.onPlatformState(playbackState, duration, running)
    }
  }

  override fun onPlayWhenReadyChanged(
    playWhenReady: Boolean,
    reason: Int,
  ) {
    if (generation == standingGeneration()) {
      if (playWhenReady) seeks.started() else seeks.stopped()
    }
    followTransport(playWhenReady, player()?.playbackState ?: Player.STATE_IDLE)
    dispatch { status.onPlayWhenReadyChanged(playWhenReady, reason) }
  }

  private fun followTransport(
    playWhenReady: Boolean,
    playbackState: Int,
  ) {
    if (generation != standingGeneration()) return
    val loaded = playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING
    if (playWhenReady && loaded) loops.startMirror() else loops.stopMirror()
  }

  override fun onPositionDiscontinuity(
    oldPosition: Player.PositionInfo,
    newPosition: Player.PositionInfo,
    reason: Int,
  ) {
    if (reason != Player.DISCONTINUITY_REASON_SEEK && reason != Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
      return
    }
    val landed = newPosition.positionMs
    if (!seeks.landsOn(landed)) return
    val serial = seeks.playerSerial
    report { status.platformPositionMs = landed }
    dispatch { seeks.accepted(serial) }
  }

  override fun onRenderedFirstFrame() {
    dispatch { status.onRenderedFirstFrame() }
  }

  override fun onPlayerError(error: PlaybackException) {
    val reported = error.toPlaybackError()
    report {
      if (absorbs(error)) return@report
      components.attachFailure(reported, error.platformFailure())
      status.onPlayerError(reported)
    }
    dispatch { seeks.framesStopped() }
  }

  private fun dispatch(block: () -> Unit) {
    if (generation != standingGeneration()) return
    scope.launch { if (generation == standingGeneration()) block() }
  }

  private fun report(block: () -> Unit) {
    if (generation != standingGeneration()) return
    loads.report(block)
  }
}

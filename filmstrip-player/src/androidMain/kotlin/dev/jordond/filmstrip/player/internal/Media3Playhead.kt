package dev.jordond.filmstrip.player.internal

import androidx.media3.common.Player
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal fun playheadOf(
  positionMs: Long,
  landing: Duration?,
  mediaLanding: Duration? = landing,
): Duration = landing?.takeIf { (mediaLanding ?: it).toMediaMs() == positionMs } ?: positionMs.milliseconds

internal fun Player.skipsSeekTo(
  positionMs: Long,
  restingMs: Long = currentPosition,
): Boolean {
  val prepared = playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING
  return prepared && !isPlaying && restingMs == positionMs
}

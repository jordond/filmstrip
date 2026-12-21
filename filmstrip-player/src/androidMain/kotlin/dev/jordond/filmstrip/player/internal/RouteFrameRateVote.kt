package dev.jordond.filmstrip.player.internal

import android.os.Build
import android.view.Surface
import dev.jordond.filmstrip.media.FrameRate

internal fun routeSurfaceFrameRateOf(
  frameRate: FrameRate?,
  playing: Boolean,
): Float = if (playing && frameRate != null) frameRate.toDouble().toFloat() else NO_VOTE

internal class RouteFrameRateVote<S : Any>(
  private val surface: () -> S?,
  private val onRoute: () -> Boolean,
  private val vote: (S, Float) -> Unit,
) {
  private var frameRate: FrameRate? = null

  private var playing = false

  private var voted: Float? = null

  private var votedOn: S? = null

  @Synchronized
  fun load(frameRate: FrameRate) {
    this.frameRate = frameRate
    refresh()
  }

  @Synchronized
  fun playing(playing: Boolean) {
    this.playing = playing
    refresh()
  }

  @Synchronized
  fun renew() {
    voted = null
    refresh()
  }

  private fun refresh() {
    if (!onRoute()) {
      release()
      return
    }
    val target = surface() ?: return
    val rate = routeSurfaceFrameRateOf(frameRate, playing)
    if (rate == voted) return
    vote(target, rate)
    voted = rate
    votedOn = target
  }

  private fun release() {
    val target = votedOn ?: return
    if (voted != NO_VOTE) vote(target, NO_VOTE)
    voted = null
    votedOn = null
  }
}

internal fun voteSurfaceFrameRate(
  surface: Surface,
  rate: Float,
) {
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !surface.isValid) return
  val compatibility =
    if (rate == NO_VOTE) Surface.FRAME_RATE_COMPATIBILITY_DEFAULT else Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
  try {
    surface.setFrameRate(rate, compatibility)
  } catch (_: IllegalStateException) {
    return
  }
}

private const val NO_VOTE = 0f

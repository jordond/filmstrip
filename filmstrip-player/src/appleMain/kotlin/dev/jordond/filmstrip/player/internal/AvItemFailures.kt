package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.avfoundation.internal.failure.AVFOUNDATION_BACKEND
import dev.jordond.filmstrip.diagnostics.attachFailure
import dev.jordond.filmstrip.diagnostics.platformFailure
import dev.jordond.filmstrip.export.EngineComponents
import dev.jordond.filmstrip.player.PlaybackError
import platform.AVFoundation.AVPlayerItem
import platform.Foundation.NSError

internal class AvItemFailures(
  private val attached: () -> AVPlayerItem?,
  private val components: EngineComponents,
  private val onFailed: (PlaybackError) -> Unit,
  private val onFailedAgain: (PlaybackError) -> Unit,
  private val onStoppedShort: (PlaybackError) -> Unit,
  private val onResumed: () -> Unit,
) {
  private var failedItem: AVPlayerItem? = null

  var stoppedShortError: PlaybackError? = null
    private set

  fun statusFailed(target: AVPlayerItem) {
    val error = target.playbackError().attaching(target.error)
    val reported = failedItem === target || stoppedShortError != null
    failedItem = target
    if (reported) onFailedAgain(error) else onFailed(error)
  }

  fun stoppedShort(
    stopped: AVPlayerItem,
    reason: NSError?,
  ) {
    if (stopped !== attached() || stopped === failedItem || stoppedShortError != null) return
    val error = stopped.stoppedShortError(reason).attaching(stopped.error ?: reason)
    stoppedShortError = error
    onStoppedShort(error)
  }

  fun resumed() {
    if (stoppedShortError == null) return
    stoppedShortError = null
    onResumed()
  }

  private fun PlaybackError.attaching(platform: NSError?): PlaybackError =
    also { if (platform != null) components.attachFailure(it, platform.platformFailure(AVFOUNDATION_BACKEND)) }

  fun clear() {
    failedItem = null
    stoppedShortError = null
  }
}

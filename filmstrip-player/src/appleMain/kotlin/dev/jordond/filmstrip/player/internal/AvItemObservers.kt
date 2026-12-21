package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.player.PlaybackError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeErrorKey
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemPlaybackStalledNotification
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVPlayerLayer
import platform.AVFoundation.AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
import platform.AVFoundation.AVPlayerWaitingToMinimizeStallsReason
import platform.AVFoundation.playbackBufferEmpty
import platform.AVFoundation.playbackLikelyToKeepUp
import platform.AVFoundation.reasonForWaitingToPlay
import platform.AVFoundation.timeControlStatus
import platform.Foundation.NSError
import platform.Foundation.NSUnderlyingErrorKey

internal class AvItemObservers(
  private val scope: CoroutineScope,
  private val player: AVPlayer,
  private val boundary: AvCallbackBoundary,
  onChanged: () -> Unit,
  private val onReachedEnd: () -> Unit,
  private val onFailedToPlayToEnd: (AVPlayerItem, NSError?) -> Unit,
  private val onStalled: () -> Unit,
  private val onFirstFrame: () -> Unit,
) {
  private val observer = AvKeyValueObserver(boundary) { scope.launch { onChanged() } }
  private var notifications: List<AvNotificationObserver> = emptyList()
  private var layerReady = false
  private var firstFrameEmitted = false

  var surfaceLayer: AVPlayerLayer? = null
    private set

  fun observePlayer() {
    observer.observePlayer(player)
  }

  fun observeItem(item: AVPlayerItem) {
    layerReady = false
    firstFrameEmitted = false
    observer.observeItem(item)
    notifications =
      listOf(
        AvNotificationObserver(
          AVPlayerItemDidPlayToEndTimeNotification,
          item,
          boundary,
        ) { scope.launch { onReachedEnd() } },
        AvNotificationObserver(AVPlayerItemFailedToPlayToEndTimeNotification, item, boundary) { notification ->
          val reason = notification.userInfo?.get(AVPlayerItemFailedToPlayToEndTimeErrorKey) as? NSError
          scope.launch { onFailedToPlayToEnd(item, reason) }
        },
        AvNotificationObserver(
          AVPlayerItemPlaybackStalledNotification,
          item,
          boundary,
        ) { scope.launch { onStalled() } },
      )
  }

  fun detachItem() {
    notifications.forEach { it.dispose() }
    notifications = emptyList()
    observer.observeItem(null)
  }

  fun observeLayer(layer: AVPlayerLayer?) {
    surfaceLayer = layer
    layerReady = false
    observer.observeLayer(layer)
  }

  fun reportFirstFrame(target: AVPlayerItem) {
    val showing = surfaceLayer?.readyForDisplay == true && target.status == AVPlayerItemStatusReadyToPlay
    val became = showing && !layerReady
    layerReady = showing
    if (!became || firstFrameEmitted) return

    firstFrameEmitted = true
    onFirstFrame()
  }

  fun dispose() {
    surfaceLayer = null
    observer.dispose()
  }
}

internal fun AVPlayerItem.playbackError(): PlaybackError = error.toPlaybackError()

internal fun AVPlayerItem.stoppedShortError(reason: NSError?): PlaybackError = (error ?: reason).toPlaybackError()

internal fun NSError?.toPlaybackError(): PlaybackError {
  val underlying = this?.userInfo?.get(NSUnderlyingErrorKey) as? NSError
  val description = this?.localizedDescription ?: "AVFoundation could not play this composition."
  return PlaybackError.Underlying(
    platformCode = this?.code?.toInt(),
    message = if (underlying == null) description else "$description (${underlying.domain} ${underlying.code})",
  )
}

internal fun AVPlayerItem.isStalled(): Boolean = !playbackLikelyToKeepUp || playbackBufferEmpty

internal fun AVPlayer.isWaitingOnData(): Boolean =
  timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate &&
    reasonForWaitingToPlay == AVPlayerWaitingToMinimizeStallsReason

package dev.jordond.filmstrip.player.internal

import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerRateDidChangeNotification
import platform.AVFoundation.AVPlayerRateDidChangeReasonAppBackgrounded
import platform.AVFoundation.AVPlayerRateDidChangeReasonAudioSessionInterrupted
import platform.AVFoundation.AVPlayerRateDidChangeReasonKey
import platform.Foundation.NSNotification
import platform.Foundation.NSNumber

internal actual class AvInterruptions actual constructor(
  player: AVPlayer,
  boundary: AvCallbackBoundary,
  onInterrupted: () -> Unit,
) {
  private val observers =
    listOf(
      AvNotificationObserver(AVAudioSessionInterruptionNotification, null, boundary) { notification ->
        if (notification.interruptionBegan()) onInterrupted()
      },
      AvNotificationObserver(AVAudioSessionRouteChangeNotification, null, boundary) { notification ->
        if (notification.lostItsOutput()) onInterrupted()
      },
      AvNotificationObserver(AVPlayerRateDidChangeNotification, player, boundary) { notification ->
        if (isExternalRateChange(notification.rateChangeReason())) onInterrupted()
      },
    )

  actual fun dispose() {
    observers.forEach { it.dispose() }
  }
}

internal fun isExternalRateChange(reason: String?): Boolean =
  reason == AVPlayerRateDidChangeReasonAudioSessionInterrupted ||
    reason == AVPlayerRateDidChangeReasonAppBackgrounded

private fun NSNotification.interruptionBegan(): Boolean =
  reason(AVAudioSessionInterruptionTypeKey) == AVAudioSessionInterruptionTypeBegan

private fun NSNotification.lostItsOutput(): Boolean =
  reason(AVAudioSessionRouteChangeReasonKey) == AVAudioSessionRouteChangeReasonOldDeviceUnavailable

private fun NSNotification.reason(key: String?): ULong? =
  (key?.let { userInfo?.get(it) } as? NSNumber)?.unsignedLongValue

private fun NSNotification.rateChangeReason(): String? = userInfo?.get(AVPlayerRateDidChangeReasonKey) as? String

package dev.jordond.filmstrip.player

import platform.AVFAudio.AVAudioSession
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerRateDidChangeNotification
import platform.AVFoundation.AVPlayerRateDidChangeReasonKey
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.numberWithUnsignedLong

internal fun postAudioSession(
  name: String?,
  key: String?,
  code: ULong,
) {
  NSNotificationCenter.defaultCenter.postNotificationName(
    aName = name,
    `object` = AVAudioSession.sharedInstance(),
    userInfo = mapOf<Any?, Any?>(key to NSNumber.numberWithUnsignedLong(code)),
  )
}

internal fun postRateChange(
  player: AVPlayer,
  reason: String?,
) {
  NSNotificationCenter.defaultCenter.postNotificationName(
    aName = AVPlayerRateDidChangeNotification,
    `object` = player,
    userInfo = mapOf<Any?, Any?>(AVPlayerRateDidChangeReasonKey to reason),
  )
}

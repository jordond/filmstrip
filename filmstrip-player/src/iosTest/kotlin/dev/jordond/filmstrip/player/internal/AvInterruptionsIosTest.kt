package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.player.postAudioSession
import dev.jordond.filmstrip.player.postRateChange
import io.kotest.matchers.shouldBe
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerRateDidChangeReasonAppBackgrounded
import kotlin.test.Test

class AvInterruptionsIosTest {
  @Test
  fun `an audio session interruption that began interrupts playback`() {
    heardAfter { stageAudioFocusLost() } shouldBe 1
  }

  @Test
  fun `a route change that lost its output interrupts playback`() {
    heardAfter { stageOutputLost() } shouldBe 1
  }

  @Test
  fun `the watched player put down with the app interrupts playback`() {
    heardAfter { player -> postRateChange(player, AVPlayerRateDidChangeReasonAppBackgrounded) } shouldBe 1
  }

  @Test
  fun `another player put down with the app is not heard`() {
    heardAfter { postRateChange(AVPlayer(), AVPlayerRateDidChangeReasonAppBackgrounded) } shouldBe 0
  }

  @Test
  fun `nothing is heard once disposed and disposing again is harmless`() {
    val player = AVPlayer()
    var interrupted = 0
    val interruptions = AvInterruptions(player, AvCallbackBoundary { }) { interrupted++ }

    interruptions.dispose()
    interruptions.dispose()
    stageAudioFocusLost()
    stageOutputLost()
    postRateChange(player, AVPlayerRateDidChangeReasonAppBackgrounded)

    interrupted shouldBe 0
  }

  @Test
  fun `a handler that throws reports it to the boundary instead of the system`() {
    val broken = mutableListOf<Throwable>()
    val interruptions = AvInterruptions(AVPlayer(), AvCallbackBoundary { broken += it }) { error(HANDLER_FAILED) }

    stageAudioFocusLost()

    broken.single().message shouldBe HANDLER_FAILED
    interruptions.dispose()
  }

  private fun heardAfter(post: (AVPlayer) -> Unit): Int {
    val player = AVPlayer()
    var interrupted = 0
    val interruptions = AvInterruptions(player, AvCallbackBoundary { }) { interrupted++ }
    post(player)
    interruptions.dispose()
    return interrupted
  }

  private fun stageAudioFocusLost() {
    postAudioSession(
      name = AVAudioSessionInterruptionNotification,
      key = AVAudioSessionInterruptionTypeKey,
      code = AVAudioSessionInterruptionTypeBegan,
    )
  }

  private fun stageOutputLost() {
    postAudioSession(
      name = AVAudioSessionRouteChangeNotification,
      key = AVAudioSessionRouteChangeReasonKey,
      code = AVAudioSessionRouteChangeReasonOldDeviceUnavailable,
    )
  }

  private companion object {
    const val HANDLER_FAILED = "the engine's handler failed"
  }
}

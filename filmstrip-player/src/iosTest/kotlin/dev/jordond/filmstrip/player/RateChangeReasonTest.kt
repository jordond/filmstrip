package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.player.internal.isExternalRateChange
import io.kotest.matchers.shouldBe
import platform.AVFoundation.AVPlayerRateDidChangeReasonAppBackgrounded
import platform.AVFoundation.AVPlayerRateDidChangeReasonAudioSessionInterrupted
import platform.AVFoundation.AVPlayerRateDidChangeReasonSetRateCalled
import platform.AVFoundation.AVPlayerRateDidChangeReasonSetRateFailed
import kotlin.test.Test

class RateChangeReasonTest {
  @Test
  fun `an audio session interruption is external`() {
    isExternalRateChange(AVPlayerRateDidChangeReasonAudioSessionInterrupted) shouldBe true
  }

  @Test
  fun `the app being backgrounded is external`() {
    isExternalRateChange(AVPlayerRateDidChangeReasonAppBackgrounded) shouldBe true
  }

  @Test
  fun `a rate somebody asked for is not external`() {
    isExternalRateChange(AVPlayerRateDidChangeReasonSetRateCalled) shouldBe false
    isExternalRateChange(AVPlayerRateDidChangeReasonSetRateFailed) shouldBe false
  }

  @Test
  fun `a missing or unrecognised reason is not external`() {
    isExternalRateChange(null) shouldBe false
    isExternalRateChange("") shouldBe false
    isExternalRateChange("AVPlayerRateDidChangeReasonFromALaterSystem") shouldBe false
  }
}

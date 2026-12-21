package dev.jordond.filmstrip.player.internal

import io.kotest.matchers.shouldBe
import platform.AVFoundation.AVPlayer
import platform.AppKit.NSWorkspace
import platform.AppKit.NSWorkspaceWillSleepNotification
import kotlin.test.Test

class AvInterruptionsMacosTest {
  @Test
  fun `the system going to sleep interrupts playback`() {
    var interrupted = 0
    val interruptions = AvInterruptions(AVPlayer(), AvCallbackBoundary { }) { interrupted++ }

    stageSleep()

    interrupted shouldBe 1
    interruptions.dispose()
  }

  @Test
  fun `nothing is heard once disposed and disposing again is harmless`() {
    var interrupted = 0
    val interruptions = AvInterruptions(AVPlayer(), AvCallbackBoundary { }) { interrupted++ }

    interruptions.dispose()
    interruptions.dispose()
    stageSleep()

    interrupted shouldBe 0
  }

  @Test
  fun `a handler that throws reports it to the boundary instead of the system`() {
    val broken = mutableListOf<Throwable>()
    val interruptions = AvInterruptions(AVPlayer(), AvCallbackBoundary { broken += it }) { error(HANDLER_FAILED) }

    stageSleep()

    broken.single().message shouldBe HANDLER_FAILED
    interruptions.dispose()
  }

  private fun stageSleep() {
    NSWorkspace.sharedWorkspace.notificationCenter.postNotificationName(
      aName = NSWorkspaceWillSleepNotification,
      `object` = null,
    )
  }

  private companion object {
    const val HANDLER_FAILED = "the engine's handler failed"
  }
}

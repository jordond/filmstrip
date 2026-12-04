package dev.jordond.filmstrip.player.internal

import platform.AVFoundation.AVPlayer
import platform.AppKit.NSWorkspace
import platform.AppKit.NSWorkspaceWillSleepNotification
import platform.Foundation.NSNotification
import platform.darwin.NSObjectProtocol

internal actual class AvInterruptions actual constructor(
  player: AVPlayer,
  boundary: AvCallbackBoundary,
  onInterrupted: () -> Unit,
) {
  private val center = NSWorkspace.sharedWorkspace.notificationCenter

  private var token: NSObjectProtocol? =
    center.addObserverForName(
      name = NSWorkspaceWillSleepNotification,
      `object` = null,
      queue = null,
    ) { _: NSNotification? ->
      boundary.guard(onInterrupted)
    }

  actual fun dispose() {
    token?.let { center.removeObserver(it) }
    token = null
  }
}

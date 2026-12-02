package dev.jordond.filmstrip.player.internal

import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.removeObserver
import platform.darwin.NSObjectProtocol

internal class AvNotificationObserver(
  name: String?,
  from: Any?,
  onPosted: (NSNotification) -> Unit,
) {
  private val center = NSNotificationCenter.defaultCenter

  private var token: NSObjectProtocol? =
    center.addObserverForName(name = name, `object` = from, queue = null) { notification ->
      insideObjcFrame { notification?.let(onPosted) }
    }

  fun dispose() {
    token?.let { center.removeObserver(it) }
    token = null
  }
}

package dev.jordond.filmstrip.player.internal

import platform.AVFoundation.AVPlayer

internal expect class AvInterruptions(
  player: AVPlayer,
  onInterrupted: () -> Unit,
) {
  fun dispose()
}

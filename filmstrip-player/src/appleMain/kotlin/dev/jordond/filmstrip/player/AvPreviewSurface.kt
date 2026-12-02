package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import platform.AVFoundation.AVPlayerLayer

/**
 * Hands the layer a preview surface draws into to the engine behind this player.
 *
 * The engine sets the layer's player and takes it back when the handle is cancelled. It emits
 * [PlaybackEvent.FirstFrameRendered] once [layer] starts showing the loaded composition. A player some other backend
 * built, or one with no backend at all, is left alone and the returned handle does nothing.
 *
 * Callable from any thread, and so is the handle's cancel. Cancel the handle before the layer goes away.
 *
 * @param layer The layer showing this player's output.
 * @return a handle that stops the engine watching [layer].
 */
public fun VideoPlayer.attachPreviewLayer(layer: AVPlayerLayer): Cancellable {
  val target = engine() as? AvLayerTarget ?: return Cancellable { }
  target.attachSurfaceLayer(layer)
  return Cancellable { target.detachSurfaceLayer(layer) }
}

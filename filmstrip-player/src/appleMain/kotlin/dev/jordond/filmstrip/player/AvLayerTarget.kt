package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.InternalFilmstripApi
import platform.AVFoundation.AVPlayerLayer

/**
 * An engine that shows its preview through an `AVPlayerLayer`.
 *
 * The attach call on [VideoPlayer] reaches one through [VideoPlayer.engine]. A player whose engine is not one has no
 * layer to show, and that call leaves it alone.
 */
@InternalFilmstripApi
public interface AvLayerTarget {
  /**
   * Hands [layer] this engine's player and watches it for the first frame it shows.
   *
   * @param layer The layer to show the preview in.
   */
  public fun attachSurfaceLayer(layer: AVPlayerLayer)

  /**
   * Takes this engine's player back from [layer] and stops watching it, leaving a layer attached since then alone.
   *
   * @param layer The layer to stop showing the preview in.
   */
  public fun detachSurfaceLayer(layer: AVPlayerLayer)
}

package dev.jordond.filmstrip.player

import android.graphics.Bitmap
import android.view.SurfaceView
import android.view.TextureView
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * Hands the view a preview surface draws into to the engine behind this player.
 *
 * The engine emits [PlaybackEvent.FirstFrameRendered] once [view] starts showing the loaded
 * composition. A player some other backend built, or one with no backend at all, is left alone and
 * the returned handle does nothing.
 *
 * Callable from any thread, and so is the handle's cancel. Cancel the handle before the view goes away.
 *
 * @param view The view showing this player's output.
 * @return a handle that stops the engine drawing into [view].
 */
public fun VideoPlayer.attachPreviewSurface(view: SurfaceView): Cancellable {
  val target = engine() as? Media3ViewTarget ?: return Cancellable { }
  target.attachSurfaceView(view)
  return Cancellable { target.detachView(view) }
}

/**
 * Hands the texture a preview surface draws into to the engine behind this player.
 *
 * The same contract as the [SurfaceView] overload, for a host that needs the video inside the view hierarchy, where
 * it can be faded, clipped and drawn over like any other view. The engine owns a surface over the view's texture
 * from the moment the texture exists until it is destroyed or the handle is cancelled, and takes the view's
 * `surfaceTextureListener` for as long. A texture shows SDR only, and costs a copy of every frame.
 *
 * Callable from any thread, and so is the handle's cancel. Cancel the handle before the view goes away.
 *
 * @param view The view showing this player's output.
 * @return a handle that stops the engine drawing into [view].
 */
public fun VideoPlayer.attachPreviewSurface(view: TextureView): Cancellable {
  val target = engine() as? Media3ViewTarget ?: return Cancellable { }
  target.attachTextureView(view)
  return Cancellable { target.detachView(view) }
}

/**
 * Follows the frame this player holds over its preview surface while it swaps compositions.
 *
 * A swap that changes the output geometry resizes the surface as soon as the plan is applied and
 * leaves media3 rebuilding behind it, so [onStill] hands out the frame the surface last drew and
 * then null once the new graph has drawn its own. Draw the still over the surface, letterboxed from
 * its own dimensions, and the change reads as one move instead of two.
 *
 * A still is dropped on its own after a second, so a swap that never renders cannot leave the
 * preview frozen. A player some other backend built, or one with no backend at all, reports null
 * and nothing else.
 *
 * Call from the main thread, which is where the engine confines everything a listener sees.
 *
 * @param onStill Receives the frame to hold, or null to show the live surface. Called at once with
 * whatever is standing.
 * @return a handle that stops the reports.
 */
@InternalFilmstripApi
public fun VideoPlayer.observePreviewStill(onStill: (Bitmap?) -> Unit): Cancellable {
  val target = engine() as? Media3ViewTarget
  if (target == null) {
    onStill(null)
    return Cancellable { }
  }
  return target.observeStill(onStill)
}

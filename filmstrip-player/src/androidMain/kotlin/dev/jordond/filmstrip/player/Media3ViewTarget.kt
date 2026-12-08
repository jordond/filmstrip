package dev.jordond.filmstrip.player

import android.graphics.Bitmap
import android.view.Surface
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.geometry.Size

/**
 * An engine that draws its preview into an Android view.
 *
 * The attach calls on [VideoPlayer] reach one through [VideoPlayer.engine]. A player whose engine is not one has no
 * view to draw into, and those calls leave it alone.
 */
@InternalFilmstripApi
public interface Media3ViewTarget {
  /**
   * Draws into [view] from now on, replacing whatever view the engine drew into before.
   *
   * @param view The view to draw into.
   */
  @InternalFilmstripApi
  public fun attachSurfaceView(view: SurfaceView)

  /**
   * Draws into [view] from now on, through a surface the engine owns over the view's texture.
   *
   * @param view The view to draw into.
   */
  @InternalFilmstripApi
  public fun attachTextureView(view: TextureView)

  /**
   * Stops drawing into [view], leaving a view attached since then alone.
   *
   * @param view The view to stop drawing into.
   */
  @InternalFilmstripApi
  public fun detachView(view: View)

  /**
   * Draws into [surface] from now on at [size], replacing whatever the engine drew into before.
   *
   * @param surface The surface to draw into, which the caller owns.
   * @param size The size the engine renders the frame at.
   * @return a handle that stops drawing into this attachment, a no-op once another has replaced it. Cancelling it
   * returns after the engine has let go of [surface], within a bound.
   */
  @InternalFilmstripApi
  public fun attachSurface(
    surface: Surface,
    size: Size,
  ): Cancellable

  /**
   * Follows the frame held over the view while the engine rebuilds its graph.
   *
   * @param onStill Receives the frame to hold, or null to show the live view.
   * @return A handle that stops the reports.
   */
  @InternalFilmstripApi
  public fun observeStill(onStill: (Bitmap?) -> Unit): Cancellable
}

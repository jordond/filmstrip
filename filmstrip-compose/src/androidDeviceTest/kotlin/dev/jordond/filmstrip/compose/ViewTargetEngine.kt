package dev.jordond.filmstrip.compose

import android.graphics.Bitmap
import android.view.Surface
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.Media3ViewTarget
import dev.jordond.filmstrip.player.PlayerEngine

internal class ViewTargetEngine(
  engine: RecordingEngine,
) : PlayerEngine by engine,
  Media3ViewTarget {
  override fun attachSurfaceView(view: SurfaceView) = Unit

  override fun attachTextureView(view: TextureView) = Unit

  override fun detachView(view: View) = Unit

  override fun attachSurface(
    surface: Surface,
    size: Size,
  ): Cancellable = Cancellable { }

  override fun observeStill(onStill: (Bitmap?) -> Unit): Cancellable {
    onStill(null)
    return Cancellable { }
  }
}

package dev.jordond.filmstrip.player.internal

import android.view.Surface
import android.view.SurfaceHolder
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.transformer.CompositionPlayer
import dev.jordond.filmstrip.geometry.Size
import androidx.media3.common.util.Size as Media3Size

/**
 * What a [PreviewTarget] and the surface manager ask of the player.
 *
 * This is the boundary to `CompositionPlayer`, which a host test cannot build or double. Everything above it is host
 * tested against a double of this.
 */
internal interface PreviewOutput {
  /**
   * Whether the player is playing, and so draws a new frame on its own when its surface changes.
   */
  val drawsOnItsOwn: Boolean

  /**
   * Draws into [surface] at [size] from now on.
   */
  fun set(
    surface: Surface,
    size: Size,
  )

  /**
   * Stops drawing into [surface].
   */
  fun clear(surface: Surface)

  /**
   * Draws into [holder] from now on.
   */
  fun setHolder(holder: SurfaceHolder)

  /**
   * Stops drawing into [holder].
   */
  fun clearHolder(holder: SurfaceHolder)

  /**
   * Draws the last frame again.
   */
  fun redrawLastFrame()
}

@ExperimentalApi
internal class CompositionPlayerOutput(
  private val player: CompositionPlayer,
) : PreviewOutput {
  override val drawsOnItsOwn: Boolean
    get() = player.playWhenReady && player.playbackState != Player.STATE_ENDED

  override fun set(
    surface: Surface,
    size: Size,
  ) {
    player.setVideoSurface(surface, Media3Size(size.width, size.height))
  }

  override fun clear(surface: Surface) {
    player.clearVideoSurface(surface)
  }

  override fun setHolder(holder: SurfaceHolder) {
    player.setVideoSurfaceHolder(holder)
  }

  override fun clearHolder(holder: SurfaceHolder) {
    player.clearVideoSurfaceHolder(holder)
  }

  override fun redrawLastFrame() {
    player.experimentalRedrawLastFrame()
  }
}

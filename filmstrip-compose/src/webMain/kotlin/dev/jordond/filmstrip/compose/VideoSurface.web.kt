package dev.jordond.filmstrip.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import dev.jordond.filmstrip.player.VideoPlayer

/**
 * The browser draws the composite itself, so there is no native view to attach.
 *
 * This draws the readback, the post-effect frame the encoder takes.
 */
@Composable
public actual fun VideoSurface(
  player: VideoPlayer,
  modifier: Modifier,
  contentScale: ContentScale,
  alignment: Alignment,
  type: VideoSurfaceType,
) {
  ReadbackSurface(player, modifier, contentScale, alignment)
}

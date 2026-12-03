package dev.jordond.filmstrip.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import dev.jordond.filmstrip.player.VideoPlayer

/**
 * Renders [player]'s video output, and nothing else.
 *
 * No controls, no gestures, no shutter. Compose content drawn after this composable composites on
 * top of the video on both platforms.
 *
 * This composable never owns [player]. It only attaches and detaches the render target, so create
 * the player somewhere that outlives configuration changes and pass it in.
 *
 * Size the surface to the composition's output aspect rather than the source's. With effects
 * attached the surface letterboxes instead of stretching, so a container with the wrong ratio turns
 * mostly black. The output size is on the player's preview info.
 *
 * [contentScale] and [alignment] place the picture the way they place an `Image`'s bitmap, through
 * [videoContentRect], and the surface clips whatever runs past its bounds. This is a view-level fit. It writes no
 * bars or crop into an export, so express an output frame with a crop in the composition rather than with this.
 *
 * [type] picks the kind of view the video is drawn into on Android, and changes nothing anywhere else.
 *
 * @param player The player whose output is shown.
 * @param modifier The modifier applied to the surface's box.
 * @param contentScale How the picture fills the box.
 * @param alignment Where the picture sits in the box when it does not fill it exactly.
 * @param type The kind of view the picture is drawn into on Android.
 */
@Composable
public expect fun VideoSurface(
  player: VideoPlayer,
  modifier: Modifier = Modifier,
  contentScale: ContentScale = ContentScale.Fit,
  alignment: Alignment = Alignment.Center,
  type: VideoSurfaceType = VideoSurfaceType.Default,
)

/**
 * The kind of view [VideoSurface] draws the video into.
 *
 * Only Android has more than one. iOS, the JVM and the browser draw the same way for either.
 */
public enum class VideoSurfaceType {
  /**
   * The platform's own video surface. On Android a `SurfaceView`, which shows HDR and costs no extra copy, and which
   * stays inside its box but cannot be given a clip shape, faded or transformed by the UI layer.
   */
  Default,

  /**
   * A view inside the UI layer. On Android a `TextureView`, so the video clips, fades, transforms and blends with
   * what is drawn over it like any other composable. It shows SDR only, so an HDR edit is previewed tone mapped, and
   * every frame is copied once more on its way to the screen.
   */
  Texture,
}

package dev.jordond.filmstrip.compose

import android.graphics.Bitmap
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.viewinterop.AndroidView
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.Media3ViewTarget
import dev.jordond.filmstrip.player.VideoPlayer
import dev.jordond.filmstrip.player.attachPreviewSurface
import dev.jordond.filmstrip.player.observePreviewStill
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Size as ComposeSize

/**
 * Android renders into a `SurfaceView`, or into a `TextureView` when [type] asks for one.
 *
 * The view is handed to the media3 engine behind the player, which points its player at it and reports back when it
 * has pixels, which is what closes the shutter on [VideoSurfaceState]. A player with no media3 backend under it has
 * nothing to draw into a view, so this lays out an empty box of the size it was given.
 *
 * A `SurfaceView` carries HDR and protected content. It stays inside the box this lays it out in, but ignores the
 * UI layer's clip shapes, alpha and transforms, so the video draws under anything Compose puts over it rather than
 * blending with it.
 * The still this draws over the surface during a composition swap rides on that, and only holds
 * while the view stays where it is: a `SurfaceView` that changes bounds re-punches its hole, and for
 * a frame or two the surface composites over whatever Compose had drawn on top. So the view is sized
 * from the frame on screen rather than the one being loaded, and moves when the still is dropped.
 *
 * A `TextureView` is drawn by the UI layer, so it clips, fades and blends like any other view. It shows SDR only and
 * copies every frame once more, and it is sized and covered by the still the same way.
 */
@Composable
public actual fun VideoSurface(
  player: VideoPlayer,
  modifier: Modifier,
  contentScale: ContentScale,
  alignment: Alignment,
  type: VideoSurfaceType,
) {
  if (player.engine() !is Media3ViewTarget) {
    Box(modifier)
    return
  }

  val context = LocalContext.current
  val view: View =
    remember(context, type) {
      when (type) {
        VideoSurfaceType.Default -> SurfaceView(context)
        VideoSurfaceType.Texture -> TextureView(context)
      }
    }
  val surface = rememberVideoSurfaceState(player)
  val still = previewStill(player)

  DisposableEffect(player, view) {
    val handle =
      when (view) {
        is TextureView -> player.attachPreviewSurface(view)
        is SurfaceView -> player.attachPreviewSurface(view)
        else -> Cancellable { }
      }
    onDispose { handle.cancel() }
  }

  Box(modifier.clipToBounds()) {
    key(view) {
      AndroidView(
        factory = { view },
        modifier = Modifier.videoPlacement(surface.outputSize, contentScale, alignment),
      )
    }
    still?.let { frame -> FrozenFrame(frame, contentScale, alignment) }
  }
}

@Composable
private fun previewStill(player: VideoPlayer): Bitmap? {
  var still by remember(player) { mutableStateOf<Bitmap?>(null) }

  DisposableEffect(player) {
    val handle =
      player.observePreviewStill { frame ->
        still?.takeIf { it !== frame }?.recycle()
        still = frame
      }
    onDispose { handle.cancel() }
  }

  return still
}

@Composable
private fun BoxScope.FrozenFrame(
  frame: Bitmap,
  contentScale: ContentScale,
  alignment: Alignment,
) {
  val image = remember(frame) { frame.asImageBitmap() }

  Box(modifier = Modifier.matchParentSize().background(Color.Black)) {
    Image(
      bitmap = image,
      contentDescription = null,
      contentScale = ContentScale.FillBounds,
      modifier = Modifier.videoPlacement(Size(frame.width, frame.height), contentScale, alignment),
    )
  }
}

private fun Modifier.videoPlacement(
  output: Size,
  contentScale: ContentScale,
  alignment: Alignment,
): Modifier =
  layout { measurable, constraints ->
    val box = boxSize(output, constraints, contentScale)
    if (box == null) {
      val placeable = measurable.measure(constraints)
      return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    val rect = videoContentRect(output, box, contentScale, alignment, layoutDirection)
    val x = rect.left.roundToInt()
    val y = rect.top.roundToInt()
    val width = rect.width.roundToInt()
    val height = rect.height.roundToInt()
    val boxWidth = box.width.roundToInt()
    val boxHeight = box.height.roundToInt()
    val placeable = measurable.measure(Constraints.fixed(width, height))

    layout(boxWidth, boxHeight) {
      placeable.place(x, y)
    }
  }

private fun boxSize(
  output: Size,
  constraints: Constraints,
  contentScale: ContentScale,
): ComposeSize? {
  val available =
    ComposeSize(
      if (constraints.hasBoundedWidth) constraints.maxWidth.toFloat() else Float.POSITIVE_INFINITY,
      if (constraints.hasBoundedHeight) constraints.maxHeight.toFloat() else Float.POSITIVE_INFINITY,
    )
  if (available.width.isFinite() && available.height.isFinite()) return available
  if (output.width <= 0 || output.height <= 0) return null
  if (!available.width.isFinite() && !available.height.isFinite()) return null

  return videoContentRect(output, available, contentScale, Alignment.TopStart, LayoutDirection.Ltr).size
}

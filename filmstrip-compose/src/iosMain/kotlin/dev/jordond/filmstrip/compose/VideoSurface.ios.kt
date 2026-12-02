package dev.jordond.filmstrip.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import dev.jordond.filmstrip.player.AvLayerTarget
import dev.jordond.filmstrip.player.VideoPlayer
import dev.jordond.filmstrip.player.attachPreviewLayer
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCClass
import kotlinx.cinterop.readValue
import platform.AVFoundation.AVLayerVideoGravity
import platform.AVFoundation.AVLayerVideoGravityResize
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVPlayerLayer
import platform.CoreGraphics.CGRectZero
import platform.UIKit.UIView
import platform.UIKit.UIViewMeta

/**
 * iOS renders into a `UIView` whose backing layer is an `AVPlayerLayer`.
 *
 * The layer is handed to the Apple engine behind the player, which sets its player on it and reports back when it has
 * pixels, which is what closes the shutter on [VideoSurfaceState]. A player with no Apple backend under it has nothing
 * to show in a layer, so this lays out an empty box of the size it was given.
 *
 * The interop view sits below the Metal canvas and Compose punches a hole for it, so content drawn
 * after this composable still composites over the video and `Modifier.clip` still rounds it.
 */
@OptIn(ExperimentalForeignApi::class)
@Composable
public actual fun VideoSurface(
  player: VideoPlayer,
  modifier: Modifier,
  contentScale: VideoContentScale,
  type: VideoSurfaceType,
) {
  if (player.engine() !is AvLayerTarget) {
    Box(modifier)
    return
  }

  val view = remember { PlayerLayerView() }
  val gravity = contentScale.videoGravity()

  DisposableEffect(player, view) {
    val handle = player.attachPreviewLayer(view.playerLayer)
    onDispose { handle.cancel() }
  }

  UIKitView(
    factory = { view },
    modifier = modifier,
    update = { hosted ->
      hosted.playerLayer.videoGravity = gravity
    },
  )
}

@OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
private class PlayerLayerView : UIView(frame = CGRectZero.readValue()) {
  val playerLayer: AVPlayerLayer get() = layer as AVPlayerLayer

  companion object : UIViewMeta() {
    override fun layerClass(): ObjCClass = AVPlayerLayer
  }
}

private fun VideoContentScale.videoGravity(): AVLayerVideoGravity =
  when (this) {
    VideoContentScale.Fit -> AVLayerVideoGravityResizeAspect
    VideoContentScale.Crop -> AVLayerVideoGravityResizeAspectFill
    VideoContentScale.Stretch -> AVLayerVideoGravityResize
  }

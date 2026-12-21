package dev.jordond.filmstrip.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.viewinterop.UIKitView
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.AvLayerTarget
import dev.jordond.filmstrip.player.VideoPlayer
import dev.jordond.filmstrip.player.attachPreviewLayer
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCClass
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import platform.AVFoundation.AVLayerVideoGravityResize
import platform.AVFoundation.AVPlayerLayer
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGRectZero
import platform.UIKit.UIView
import platform.UIKit.UIViewMeta
import androidx.compose.ui.geometry.Size as ComposeSize

/**
 * iOS renders into a `UIView` whose backing layer is an `AVPlayerLayer`.
 *
 * The layer is handed to the Apple engine behind the player, which sets its player on it and reports back when it has
 * pixels, which is what closes the shutter on [VideoSurfaceState]. A player with no Apple backend under it has nothing
 * to show in a layer, so this lays out an empty box of the size it was given.
 *
 * That view sits inside a clipping container the size of the box. The container frames it to [videoContentRect] on
 * every layout pass and the layer stretches the picture to that frame, so the picture lands where a crop box or a
 * stage drawn over it expects for every [ContentScale] and [Alignment].
 *
 * The interop view sits below the Metal canvas and Compose punches a hole for it, so content drawn
 * after this composable still composites over the video and `Modifier.clip` still rounds it.
 */
@OptIn(ExperimentalForeignApi::class)
@Composable
public actual fun VideoSurface(
  player: VideoPlayer,
  modifier: Modifier,
  contentScale: ContentScale,
  alignment: Alignment,
  type: VideoSurfaceType,
) {
  if (player.engine() !is AvLayerTarget) {
    Box(modifier)
    return
  }

  val container = remember { VideoContainerView() }
  val surface = rememberVideoSurfaceState(player)
  val output = surface.outputSize
  val layoutDirection = LocalLayoutDirection.current

  DisposableEffect(player, container) {
    val handle = player.attachPreviewLayer(container.playerView.playerLayer)
    onDispose { handle.cancel() }
  }

  UIKitView(
    factory = { container },
    modifier = modifier,
    update = { hosted ->
      hosted.place(output, contentScale, alignment, layoutDirection)
    },
  )
}

@OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
internal class VideoContainerView : UIView(frame = CGRectZero.readValue()) {
  val playerView = PlayerLayerView()
  private var output = Size(0, 0)
  private var contentScale: ContentScale = ContentScale.Fit
  private var alignment: Alignment = Alignment.Center
  private var layoutDirection = LayoutDirection.Ltr

  init {
    clipsToBounds = true
    playerView.playerLayer.videoGravity = AVLayerVideoGravityResize
    addSubview(playerView)
  }

  fun place(
    output: Size,
    contentScale: ContentScale,
    alignment: Alignment,
    layoutDirection: LayoutDirection,
  ) {
    this.output = output
    this.contentScale = contentScale
    this.alignment = alignment
    this.layoutDirection = layoutDirection
    setNeedsLayout()
  }

  override fun layoutSubviews() {
    super.layoutSubviews()
    val scale = contentScaleFactor
    val (width, height) = bounds.useContents { size.width to size.height }
    val rect =
      videoContentRect(
        output,
        ComposeSize((width * scale).toFloat(), (height * scale).toFloat()),
        contentScale,
        alignment,
        layoutDirection,
      )
    playerView.setFrame(
      CGRectMake(rect.left / scale, rect.top / scale, rect.width / scale, rect.height / scale),
    )
  }
}

@OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
internal class PlayerLayerView : UIView(frame = CGRectZero.readValue()) {
  val playerLayer: AVPlayerLayer get() = layer as AVPlayerLayer

  companion object : UIViewMeta() {
    override fun layerClass(): ObjCClass = AVPlayerLayer
  }
}

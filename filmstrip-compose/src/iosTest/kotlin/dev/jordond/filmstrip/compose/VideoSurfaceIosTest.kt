package dev.jordond.filmstrip.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.AvLayerTarget
import dev.jordond.filmstrip.player.PlayerEngine
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.AVFoundation.AVLayerVideoGravityResize
import platform.AVFoundation.AVPlayerLayer
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSDate
import platform.Foundation.NSRunLoop
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.UIKit.UIView
import platform.UIKit.UIWindow
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import androidx.compose.ui.geometry.Size as ComposeSize

@OptIn(ExperimentalTestApi::class, ExperimentalForeignApi::class)
class VideoSurfaceIosTest {
  @Test
  fun aPlayerWithNoAppleBackendLaysOutAnEmptyBoxOfItsSize() =
    runComposeUiTest {
      val filmstrip = filmstripWith(RecordingEngine())
      setContent {
        val player = rememberVideoPlayer(filmstrip, testComposition("surface.mp4"))
        VideoSurface(player, Modifier.size(BOX_DP.dp).testTag(SURFACE))
      }

      onNodeWithTag(SURFACE).assertWidthIsEqualTo(BOX_DP.dp).assertHeightIsEqualTo(BOX_DP.dp)
    }

  @Test
  fun theLayerIsAttachedStretchedToItsFrameAndDetachedOnRelease() {
    val engine = LayerTargetEngine(RecordingEngine())
    val player = filmstripWith(engine).preview(testComposition("surface.mp4"))
    var shown by mutableStateOf(true)
    val window = UIWindow(frame = CGRectMake(0.0, 0.0, BOX_DP.toDouble(), BOX_DP.toDouble()))
    window.rootViewController =
      ComposeUIViewController(configure = { enforceStrictPlistSanityCheck = false }) {
        if (shown) VideoSurface(player, Modifier.fillMaxSize(), ContentScale.Crop, Alignment.TopStart)
      }
    window.makeKeyAndVisible()

    try {
      val layer = awaitValue("the player layer to be laid out") { window.playerLayer() }
      awaitValue("the layer to be attached") { true.takeIf { engine.attached.lastOrNull() == layer } }
      layer.videoGravity shouldBe AVLayerVideoGravityResize

      shown = false
      awaitValue("the layer to be detached") { true.takeIf { engine.detached.lastOrNull() == layer } }
    } finally {
      window.hidden = true
      window.rootViewController = null
      player.close()
    }
  }

  @Test
  fun thePlayerViewIsFramedToTheSharedRectangle() {
    val container = VideoContainerView()
    container.setFrame(CGRectMake(0.0, 0.0, 300.0, 300.0))

    container.place(OUTPUT, ContentScale.Fit, Alignment.Center, LayoutDirection.Ltr)
    container.layoutIfNeeded()
    container.playerFrame() shouldBe container.expected(ContentScale.Fit, Alignment.Center)

    container.place(OUTPUT, ContentScale.Crop, Alignment.TopStart, LayoutDirection.Ltr)
    container.layoutIfNeeded()
    container.playerFrame() shouldBe container.expected(ContentScale.Crop, Alignment.TopStart)

    container.setFrame(CGRectMake(0.0, 0.0, 120.0, 400.0))
    container.layoutIfNeeded()
    container.playerFrame() shouldBe container.expected(ContentScale.Crop, Alignment.TopStart)
  }

  private fun VideoContainerView.playerFrame(): List<Double> =
    playerView.frame.useContents { listOf(origin.x, origin.y, size.width, size.height) }

  private fun VideoContainerView.expected(
    contentScale: ContentScale,
    alignment: Alignment,
  ): List<Double> {
    val scale = contentScaleFactor
    val (width, height) = bounds.useContents { size.width to size.height }
    val rect =
      videoContentRect(
        OUTPUT,
        ComposeSize((width * scale).toFloat(), (height * scale).toFloat()),
        contentScale,
        alignment,
        LayoutDirection.Ltr,
      )
    return CGRectMake(rect.left / scale, rect.top / scale, rect.width / scale, rect.height / scale)
      .useContents { listOf(origin.x, origin.y, size.width, size.height) }
  }

  private fun UIView.playerLayer(): AVPlayerLayer? =
    (layer as? AVPlayerLayer) ?: subviews.firstNotNullOfOrNull { (it as UIView).playerLayer() }

  private fun <T : Any> awaitValue(
    description: String,
    read: () -> T?,
  ): T {
    val deadline = TimeSource.Monotonic.markNow() + BUDGET
    while (deadline.hasNotPassedNow()) {
      read()?.let { return it }
      NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(TICK_SECONDS))
    }
    return read() ?: fail("Timed out after $BUDGET waiting for $description.")
  }

  /**
   * [engine] recording the layers a surface hands it, with no player behind it to show.
   */
  private class LayerTargetEngine(
    engine: RecordingEngine,
  ) : PlayerEngine by engine,
    AvLayerTarget {
    val attached = mutableListOf<AVPlayerLayer>()
    val detached = mutableListOf<AVPlayerLayer>()

    override fun attachSurfaceLayer(layer: AVPlayerLayer) {
      attached += layer
    }

    override fun detachSurfaceLayer(layer: AVPlayerLayer) {
      detached += layer
    }
  }

  private companion object {
    const val SURFACE = "surface"
    const val BOX_DP = 300
    val OUTPUT = Size(1920, 1080)
    const val TICK_SECONDS = 0.05
    val BUDGET = 10.seconds
  }
}

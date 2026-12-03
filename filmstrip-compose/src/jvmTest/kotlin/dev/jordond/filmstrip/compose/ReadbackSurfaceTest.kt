package dev.jordond.filmstrip.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.ReadbackResult
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import androidx.compose.ui.geometry.Size as ComposeSize

@OptIn(ExperimentalTestApi::class)
class ReadbackSurfaceTest {
  @Test
  fun `the frame is drawn into the rectangle the output aspect fits`() =
    runComposeUiTest {
      val readback = ScriptedReadback { ReadbackResult.Success(solidFrame(Size(4, 2), Color.Red)) }
      val engine = RecordingEngine(readback)
      showSurface(engine, ContentScale.Fit)
      engine.reportPreviewInfo(previewInfo(WIDE))
      waitForIdle()

      val pixels = capture()
      val rect = videoContentRect(WIDE, BOX, ContentScale.Fit, Alignment.Center, LayoutDirection.Ltr)
      val top = rect.top.roundToInt()
      val bottom = rect.bottom.roundToInt()

      pixels[50, 50] shouldBe Color.Red
      pixels[50, top + EDGE_MARGIN] shouldBe Color.Red
      pixels[50, bottom - 1 - EDGE_MARGIN] shouldBe Color.Red
      pixels[50, top - 1 - EDGE_MARGIN] shouldBe Color.Black
      pixels[50, bottom + EDGE_MARGIN] shouldBe Color.Black
    }

  @Test
  fun `a crop fills the box the fit would have letterboxed`() =
    runComposeUiTest {
      val readback = ScriptedReadback { ReadbackResult.Success(solidFrame(Size(4, 2), Color.Red)) }
      val engine = RecordingEngine(readback)
      showSurface(engine, ContentScale.Crop)
      engine.reportPreviewInfo(previewInfo(WIDE))
      waitForIdle()

      val pixels = capture()

      pixels[50, 50] shouldBe Color.Red
      pixels[50, 5] shouldBe Color.Red
      pixels[50, 94] shouldBe Color.Red
    }

  @Test
  fun `a crop at top start draws nothing past the box`() =
    runComposeUiTest {
      val readback = ScriptedReadback { ReadbackResult.Success(solidFrame(Size(4, 2), Color.Red)) }
      val engine = RecordingEngine(readback)
      setContent {
        val player = rememberVideoPlayer(filmstripWith(engine), testComposition("surface.mp4"))
        Box(Modifier.size(200.dp).background(Color.Blue)) {
          Box(Modifier.align(Alignment.Center).size(100.dp)) {
            ReadbackSurface(player, Modifier.fillMaxSize(), ContentScale.Crop, Alignment.TopStart)
          }
        }
      }
      engine.reportPreviewInfo(previewInfo(WIDE))
      waitForIdle()

      val pixels = capture()

      pixels[60, 100] shouldBe Color.Red
      pixels[140, 100] shouldBe Color.Red
      pixels[160, 100] shouldBe Color.Blue
      pixels[40, 100] shouldBe Color.Blue
    }

  @Test
  fun `nothing is drawn while the output size is still unknown`() =
    runComposeUiTest {
      val readback = ScriptedReadback { ReadbackResult.Success(solidFrame(Size(4, 2), Color.Red)) }
      val engine = RecordingEngine(readback)
      showSurface(engine, ContentScale.Fit)
      waitForIdle()

      readback.requested.shouldNotBeEmpty()
      capture()[50, 50] shouldBe Color.Black
    }

  @Test
  fun `a failed readback leaves the surface empty`() =
    runComposeUiTest {
      val readback = ScriptedReadback { ReadbackResult.Failure(PlaybackError.SourceUnreadable("nothing to read")) }
      val engine = RecordingEngine(readback)
      showSurface(engine, ContentScale.Fit)
      engine.reportPreviewInfo(previewInfo(WIDE))
      waitForIdle()

      readback.requested.shouldNotBeEmpty()
      capture()[50, 50] shouldBe Color.Black
    }

  @Test
  fun `a moved playhead asks for the frame there and draws it in place of the last one`() =
    runComposeUiTest {
      val readback =
        ScriptedReadback { position ->
          val color = if (position == Duration.ZERO) Color.Red else Color.Blue
          ReadbackResult.Success(solidFrame(Size(4, 2), color))
        }
      val engine = RecordingEngine(readback)
      showSurface(engine, ContentScale.Fit)
      engine.reportPreviewInfo(previewInfo(WIDE))
      waitForIdle()
      capture()[50, 50] shouldBe Color.Red

      engine.reportPosition(ON_TICK)
      waitForIdle()

      readback.requested.last() shouldBe ON_TICK
      capture()[50, 50] shouldBe Color.Blue
    }

  @Test
  fun `a surface shown before the load finishes draws the first frame once it does`() =
    runComposeUiTest {
      var loaded = false
      val readback =
        ScriptedReadback {
          if (loaded) {
            ReadbackResult.Success(solidFrame(Size(4, 2), Color.Red))
          } else {
            ReadbackResult.Failure(PlaybackError.SourceUnreadable("nothing loaded yet"))
          }
        }
      val engine = RecordingEngine(readback, initialState = RecordingEngine.PREPARING)
      showSurface(engine, ContentScale.Fit)
      engine.reportPreviewInfo(previewInfo(WIDE))
      waitForIdle()
      capture()[50, 50] shouldBe Color.Black

      loaded = true
      engine.reportState(RecordingEngine.READY)
      waitForIdle()

      capture()[50, 50] shouldBe Color.Red
    }

  @Test
  fun `a rebuild holding the playhead keeps the last frame until it can draw its own`() =
    runComposeUiTest {
      var color = Color.Red
      val readback = ScriptedReadback { ReadbackResult.Success(solidFrame(Size(4, 2), color)) }
      val engine = RecordingEngine(readback)
      showSurface(engine, ContentScale.Fit)
      engine.reportPreviewInfo(previewInfo(WIDE))
      waitForIdle()
      capture()[50, 50] shouldBe Color.Red

      color = Color.Blue
      engine.reportState(RecordingEngine.PREPARING)
      waitForIdle()
      capture()[50, 50] shouldBe Color.Red

      engine.reportState(RecordingEngine.READY)
      waitForIdle()
      capture()[50, 50] shouldBe Color.Blue
    }

  @Test
  fun `a readback still in flight is cancelled once the playhead moves past it`() =
    runComposeUiTest {
      val readback = ScriptedReadback { null }
      val engine = RecordingEngine(readback, initialState = RecordingEngine.PREPARING)
      showSurface(engine, ContentScale.Fit)
      engine.reportState(RecordingEngine.READY)
      waitForIdle()

      engine.reportPosition(ON_TICK)
      waitForIdle()

      readback.requested shouldBe listOf(Duration.ZERO, ON_TICK)
      readback.cancelled shouldBe listOf(Duration.ZERO)
    }

  private fun ComposeUiTest.showSurface(
    engine: RecordingEngine,
    contentScale: ContentScale,
  ) {
    setContent {
      val player = rememberVideoPlayer(filmstripWith(engine), testComposition("surface.mp4"))
      SurfaceBox { ReadbackSurface(player, Modifier.fillMaxSize(), contentScale, Alignment.Center) }
    }
    waitForIdle()
  }

  private fun ComposeUiTest.capture(): PixelMap = onRoot().captureToImage().toPixelMap()

  private companion object {
    val WIDE = Size(200, 100)
    val BOX = ComposeSize(100f, 100f)

    val ON_TICK = 990.milliseconds

    const val EDGE_MARGIN = 2
  }
}

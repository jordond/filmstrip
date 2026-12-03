package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
class TimelineParametersUiTest {
  @Test
  fun `the defaults stack the ruler over the strip`() =
    runComposeUiTest {
      showTimeline()

      onNodeWithTag(TIMELINE).assertHeightIsEqualTo(
        TimelineDefaults.RulerHeight + TimelineDefaults.StripHeight,
      )
    }

  @Test
  fun `the ruler and strip are drawn at the heights asked for`() =
    runComposeUiTest {
      showTimeline(stripHeight = 40.dp, ruler = { TimelineRuler(height = 20.dp) })

      onNodeWithTag(TIMELINE).assertHeightIsEqualTo(60.dp)
    }

  @Test
  fun `a timeline with an empty ruler slot is only as tall as its strip`() =
    runComposeUiTest {
      showTimeline(stripHeight = 40.dp, ruler = { })

      onNodeWithTag(TIMELINE).assertHeightIsEqualTo(40.dp)
    }

  @Test
  fun `the tile width sets the grid the strip is cut into`() =
    runComposeUiTest {
      lateinit var timeline: TimelineState
      showTimeline(tileWidth = 60.dp, overlay = { timeline = this.timeline })

      timeline.grid.tileWidthPx shouldBe 60
    }

  @Test
  fun `the playhead is drawn by the default overlay and not by one that leaves it out`() =
    runComposeUiTest {
      var showPlayhead by mutableStateOf(true)
      lateinit var timeline: TimelineState
      showTimeline(
        position = { PLAYHEAD },
        colors = TimelineDefaults.colors(playhead = Color.Red),
        overlay = {
          timeline = this.timeline
          if (showPlayhead) TimelinePlayhead({ PLAYHEAD })
        },
      )
      val x = timeline.scale.xOf(PLAYHEAD).toInt()

      redInStripAt(x) shouldBe true

      showPlayhead = false
      waitForIdle()

      redInStripAt(x) shouldBe false
    }

  @Test
  fun `the strip follows the playhead off screen only while following is on`() =
    runComposeUiTest {
      val (scroll, timeline) = followedScroll(followPlayhead = true)

      scroll shouldBe timeline.scale.xOf(FOLLOWED) - 200f
    }

  @Test
  fun `a strip that is not following stays where it was`() =
    runComposeUiTest {
      followedScroll(followPlayhead = false).first shouldBe 0f
    }

  @Test
  fun `a modified wheel steps the zoom unless user zoom is off`() =
    runComposeUiTest {
      var userZoomEnabled by mutableStateOf(true)
      lateinit var timeline: TimelineState
      showTimeline(userZoomEnabled = { userZoomEnabled }, overlay = { timeline = this.timeline })

      val before = timeline.zoom
      wheelZoomIn()
      val zoomed = timeline.zoom
      zoomed shouldNotBe before

      userZoomEnabled = false
      waitForIdle()
      wheelZoomIn()

      timeline.zoom shouldBe zoomed
    }

  private fun ComposeUiTest.followedScroll(followPlayhead: Boolean): Pair<Float, TimelineState> {
    var position by mutableStateOf(Duration.ZERO)
    lateinit var timeline: TimelineState
    setContent {
      Stage {
        Timeline(
          renderer = Filmstrip { autoRegister(false) },
          composition = COMPOSITION,
          state = rememberTimelineState(DURATION, initialZoom = TimelineZoom.of(3)),
          position = { position },
          isPlaying = true,
          followPlayhead = followPlayhead,
          overlay = { timeline = this.timeline },
        )
      }
    }
    waitForIdle()

    position = FOLLOWED
    waitForIdle()

    return timeline.scrollPx() to timeline
  }

  private fun ComposeUiTest.showTimeline(
    stripHeight: Dp = TimelineDefaults.StripHeight,
    tileWidth: Dp = TimelineDefaults.TileWidth,
    userZoomEnabled: () -> Boolean = { true },
    position: () -> Duration = { Duration.ZERO },
    colors: TimelineColors = TimelineDefaults.colors(),
    ruler: @Composable TimelineScope.() -> Unit = { TimelineRuler() },
    overlay: @Composable TimelineScope.() -> Unit = { TimelinePlayhead(position) },
  ) {
    setContent {
      Stage {
        Timeline(
          renderer = Filmstrip { autoRegister(false) },
          composition = COMPOSITION,
          state = rememberTimelineState(DURATION, tileWidth = tileWidth),
          position = position,
          isPlaying = false,
          modifier = Modifier.testTag(TIMELINE),
          colors = colors,
          stripHeight = stripHeight,
          userZoomEnabled = userZoomEnabled(),
          ruler = ruler,
          overlay = overlay,
        )
      }
    }
    waitForIdle()
  }

  private fun ComposeUiTest.redInStripAt(x: Int): Boolean {
    val pixels = onRoot().captureToImage().toPixelMap()
    val row = (TimelineDefaults.RulerHeight + TimelineDefaults.StripHeight / 2).value.toInt()
    return (x - 1..x + 1).any { pixels[it, row] == Color.Red }
  }

  private fun ComposeUiTest.wheelZoomIn() {
    onRoot().performKeyInput { keyDown(Key.CtrlLeft) }
    onRoot().performMouseInput {
      moveTo(Offset(200f, TimelineDefaults.RulerHeight.value + 10f))
      scroll(-3f)
    }
    onRoot().performKeyInput { keyUp(Key.CtrlLeft) }
    waitForIdle()
  }

  @Composable
  private fun Stage(content: @Composable () -> Unit) {
    Box(Modifier.size(width = 400.dp, height = 120.dp)) { content() }
  }

  private companion object {
    const val TIMELINE = "timeline"
    val DURATION = 60.seconds
    val PLAYHEAD = 10.seconds

    val FOLLOWED = 40.seconds

    val COMPOSITION =
      Composition(
        tracks = listOf(Track(listOf(Clip(MediaSource.ofPath("timeline.mp4"), TimeRange.of(Duration.ZERO, DURATION))))),
      )
  }
}

package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
class TimelineScopeUiTest {
  @Test
  fun `an overlay that matches its parent covers the strip and not the ruler`() =
    runComposeUiTest {
      showTimeline { Box(Modifier.matchParentSize().testTag(CHROME)) }

      onNodeWithTag(CHROME)
        .assertTopPositionInRootIsEqualTo(TimelineDefaults.RulerHeight)
        .assertHeightIsEqualTo(TimelineDefaults.StripHeight)
        .assertWidthIsEqualTo(400.dp)
    }

  @Test
  fun `an overlay aligns itself inside the strip's box`() =
    runComposeUiTest {
      showTimeline { Box(Modifier.align(Alignment.BottomEnd).size(CHROME_SIZE).testTag(CHROME)) }

      onNodeWithTag(CHROME)
        .assertLeftPositionInRootIsEqualTo(400.dp - CHROME_SIZE)
        .assertTopPositionInRootIsEqualTo(
          TimelineDefaults.RulerHeight + TimelineDefaults.StripHeight - CHROME_SIZE,
        )
    }

  @Test
  fun `the follow an overlay is handed is the one steering the strip`() =
    runComposeUiTest {
      var position by mutableStateOf(Duration.ZERO)
      lateinit var timeline: TimelineState
      lateinit var follow: PlayheadFollow
      showTimeline(position = { position }, isPlaying = true, zoom = TimelineZoom.of(3)) {
        timeline = this.timeline
        follow = this.follow
      }

      follow.disengage()
      waitForIdle()
      position = 40.seconds
      waitForIdle()

      timeline.scrollPx() shouldBe 0f

      follow.engage()
      waitForIdle()
      position = 41.seconds
      waitForIdle()

      timeline.scrollPx() shouldBe timeline.scale.xOf(41.seconds) - 200f
    }

  @Test
  fun `each scoped part draws where its unscoped twin does at the same scale and scroll`() =
    runComposeUiTest {
      val range = TimeRange.of(12.seconds, 31.seconds)
      val colors =
        TimelineColors(
          Color.Black,
          Color.Gray,
          Color.Cyan,
          Color.Black,
          Color.Red,
          Color.Green,
          Color.Blue,
          Color.Magenta,
        )
      val offset = { 2.seconds }
      val position = { 5.seconds }
      lateinit var state: TimelineState
      setContent {
        state = rememberTimelineState(DURATION, initialZoom = TimelineZoom.of(4))
        val follow = remember { PlayheadFollow() }
        Column {
          strip(state)
          listOf(SCOPED, TWIN).forEach { tag ->
            Box(Modifier.size(width = 400.dp, height = 96.dp).background(Color.White).testTag(tag)) {
              if (tag == SCOPED) {
                val scope = TimelineOverlay(this, state, follow, colors, offset)
                Column {
                  scope.TimelineRuler()
                  Box(Modifier.height(TimelineDefaults.StripHeight)) {
                    TimelineOverlay(this, state, follow, colors, offset).run {
                      TimelineTrim(range, onRangeChange = { })
                      TimelinePlayhead(position)
                    }
                  }
                }
              } else {
                Column {
                  TimelineRuler(state.scale, scrollPx = state::scrollPx, colors = colors)
                  Box(Modifier.height(TimelineDefaults.StripHeight)) {
                    TimelineTrim(range, state.scale, onRangeChange = { }, scrollPx = state::scrollPx, colors = colors)
                    TimelinePlayhead(
                      position,
                      state.scale,
                      scrollPx = state::scrollPx,
                      sourceOffset = offset,
                      colors = colors,
                    )
                  }
                }
              }
            }
          }
        }
      }
      state.listState.scrollStripTo(state.grid, 100f)
      waitForIdle()

      val scoped = onNodeWithTag(SCOPED).captureToImage().toPixelMap()
      val twin = onNodeWithTag(TWIN).captureToImage().toPixelMap()
      val differing =
        (0 until scoped.height).sumOf { y -> (0 until scoped.width).count { x -> scoped[x, y] != twin[x, y] } }
      differing shouldBe 0
      (0 until scoped.width).count { x -> scoped[x, 60] == Color.Red } shouldBeGreaterThan 0
    }

  private fun ComposeUiTest.showTimeline(
    position: () -> Duration = { Duration.ZERO },
    isPlaying: Boolean = false,
    zoom: TimelineZoom? = null,
    overlay: @Composable TimelineScope.() -> Unit,
  ) {
    setContent {
      Box(Modifier.size(width = 400.dp, height = 120.dp)) {
        Timeline(
          renderer = Filmstrip { autoRegister(false) },
          composition = COMPOSITION,
          state = if (zoom == null) rememberTimelineState(DURATION) else rememberTimelineState(DURATION, zoom),
          position = position,
          isPlaying = isPlaying,
          overlay = overlay,
        )
      }
    }
    waitForIdle()
  }

  private companion object {
    const val CHROME = "chrome"
    const val SCOPED = "scoped"
    const val TWIN = "twin"
    val CHROME_SIZE = 24.dp
    val DURATION = 60.seconds

    val COMPOSITION =
      Composition(
        tracks = listOf(Track(listOf(Clip(MediaSource.ofPath("timeline.mp4"), TimeRange.of(Duration.ZERO, DURATION))))),
      )
  }
}

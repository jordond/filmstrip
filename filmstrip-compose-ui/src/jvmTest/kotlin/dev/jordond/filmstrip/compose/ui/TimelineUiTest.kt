package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
class TimelineUiTest {
  @Test
  fun `the overlay is handed the state the timeline is drawing itself from`() =
    runComposeUiTest {
      lateinit var hoisted: TimelineState
      lateinit var timeline: TimelineState
      lateinit var follow: PlayheadFollow
      setContent {
        hoisted = rememberTimelineState(DURATION, initialZoom = TimelineZoom.of(3))
        Stage {
          Timeline(
            renderer = Filmstrip { autoRegister(false) },
            composition = COMPOSITION,
            state = hoisted,
            position = { Duration.ZERO },
            isPlaying = false,
            overlay = {
              timeline = this.timeline
              follow = this.follow
            },
          )
        }
      }

      timeline shouldBe hoisted
      timeline.zoom shouldBe TimelineZoom.of(3)
      timeline.scale.duration shouldBe DURATION
      timeline.grid.count shouldBe 21
      follow.isEngaged shouldBe true
    }

  @Test
  fun `the overlay follows a zoom change made through the state it was given`() =
    runComposeUiTest {
      lateinit var timeline: TimelineState
      setContent {
        Stage {
          Timeline(
            renderer = Filmstrip { autoRegister(false) },
            composition = COMPOSITION,
            state = rememberTimelineState(DURATION),
            position = { Duration.ZERO },
            isPlaying = false,
            overlay = { timeline = this.timeline },
          )
        }
      }

      val state = timeline
      state.zoomTo(TimelineZoom.of(5), focusViewportPx = 0f)
      waitForIdle()

      timeline shouldBe state
      timeline.zoom shouldBe TimelineZoom.of(5)
    }

  @Test
  fun `the strip spans the duration it is given rather than the composition's own length`() =
    runComposeUiTest {
      var duration by mutableStateOf(DURATION)
      lateinit var timeline: TimelineState
      setContent {
        Stage {
          Timeline(
            renderer = Filmstrip { autoRegister(false) },
            composition = COMPOSITION,
            state = rememberTimelineState(duration, initialZoom = TimelineZoom.of(3)),
            position = { Duration.ZERO },
            isPlaying = false,
            overlay = { timeline = this.timeline },
          )
        }
      }

      timeline.scale.contentWidthPx shouldBe 960f

      duration = 30.seconds
      waitForIdle()

      timeline.scale.contentWidthPx shouldBe 480f
    }

  @Test
  fun `a pinch still steps a state the host also drives`() =
    runComposeUiTest {
      lateinit var state: TimelineState
      setContent {
        state = rememberTimelineState(DURATION, initialZoom = TimelineZoom.of(3))
        Stage {
          Timeline(
            renderer = Filmstrip { autoRegister(false) },
            composition = COMPOSITION,
            state = state,
            position = { Duration.ZERO },
            isPlaying = false,
            ruler = { },
          )
        }
      }

      state.zoomTo(TimelineZoom.of(5), focusViewportPx = 0f)
      waitForIdle()
      onRoot().performTouchInput {
        down(0, Offset(150f, 24f))
        down(1, Offset(250f, 24f))
        advanceEventTime(16L)
        updatePointerTo(0, Offset(100f, 24f))
        updatePointerTo(1, Offset(300f, 24f))
        move()
        up(0)
        up(1)
      }
      waitForIdle()

      state.zoom shouldBe TimelineZoom.of(6)
    }

  @Composable
  private fun Stage(content: @Composable () -> Unit) {
    Box(Modifier.size(width = 400.dp, height = 120.dp)) { content() }
  }

  private companion object {
    val DURATION = 60.seconds

    val COMPOSITION =
      Composition(
        tracks = listOf(Track(listOf(Clip(MediaSource.ofPath("timeline.mp4"), TimeRange.of(Duration.ZERO, DURATION))))),
      )
  }
}

package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
class TimelineStateTest {
  @Test
  fun `a fitting state fits the strip's first width and refits a later one`() =
    runComposeUiTest {
      var widthPx by mutableStateOf(300f)
      lateinit var state: TimelineState
      setContent {
        state = rememberTimelineState(DURATION, tileWidth = pxToDp(TILE_WIDTH_PX))
        strip(state, widthPx)
      }
      waitForIdle()

      val first = TimelineZoom.fitting(DURATION, 300f)
      first.step shouldBe 1
      state.zoom shouldBe first

      widthPx = 600f
      settle()

      val second = TimelineZoom.fitting(DURATION, 600f)
      second.step shouldBe 2
      state.zoom shouldBe second
    }

  @Test
  fun `a state built with an initial zoom never refits`() =
    runComposeUiTest {
      var widthPx by mutableStateOf(300f)
      lateinit var state: TimelineState
      setContent {
        state = rememberTimelineState(DURATION, initialZoom = TimelineZoom.of(6), tileWidth = pxToDp(TILE_WIDTH_PX))
        strip(state, widthPx)
      }
      waitForIdle()
      state.zoom shouldBe TimelineZoom.of(6)

      widthPx = 600f
      settle()

      state.zoom shouldBe TimelineZoom.of(6)
    }

  @Test
  fun `zoomIn on a fitting state stops the refit`() =
    runComposeUiTest {
      var widthPx by mutableStateOf(300f)
      lateinit var state: TimelineState
      setContent {
        state = rememberTimelineState(DURATION, tileWidth = pxToDp(TILE_WIDTH_PX))
        strip(state, widthPx)
      }
      waitForIdle()

      state.zoomIn(focusViewportPx = 50f)
      waitForIdle()
      val zoomed = state.zoom
      zoomed shouldBe TimelineZoom.fitting(DURATION, 300f).zoomedIn()

      widthPx = 600f
      settle()

      state.zoom shouldBe zoomed
    }

  @Test
  fun `scale and grid follow an internal zoom change, mid ladder rather than at either end`() =
    runComposeUiTest {
      lateinit var state: TimelineState
      setContent {
        state = rememberTimelineState(DURATION, initialZoom = TimelineZoom.of(3), tileWidth = pxToDp(TILE_WIDTH_PX))
      }

      state.scale.pixelsPerSecond shouldBe 16f
      state.grid.count shouldBe 21
      val positionsBefore = state.grid.positions

      state.zoom = TimelineZoom.of(4)
      waitForIdle()

      state.scale.pixelsPerSecond shouldBe 32f
      state.grid.count shouldBe 42
      state.grid.positions shouldNotBe positionsBefore
      positionsBefore.forEachIndexed { index, position -> state.grid.positions[index * 2] shouldBe position }
    }

  @Test
  fun `scrollPx reflects the list state's current scroll, not one captured at composition time`() =
    runComposeUiTest {
      lateinit var state: TimelineState
      setContent {
        state = rememberTimelineState(DURATION, initialZoom = TimelineZoom.of(3), tileWidth = pxToDp(TILE_WIDTH_PX))
        strip(state)
      }

      val scrollPx = state::scrollPx
      scrollPx() shouldBe 0f

      state.listState.scrollStripTo(state.grid, 250f)
      waitForIdle()

      scrollPx() shouldBe 250f
    }

  @Test
  fun `the list state survives a duration change, and the scroll position with it`() =
    runComposeUiTest {
      var duration by mutableStateOf(DURATION)
      lateinit var state: TimelineState
      setContent {
        state = rememberTimelineState(duration, initialZoom = TimelineZoom.of(3), tileWidth = pxToDp(TILE_WIDTH_PX))
        strip(state)
      }

      val listState = state.listState
      listState.scrollStripTo(state.grid, 250f)
      waitForIdle()

      duration = 90.seconds
      waitForIdle()

      state.listState shouldBe listState
      state.listState.stripScrollPx(state.grid) shouldBe 250f
      state.scale.duration shouldBe 90.seconds
    }

  @Test
  fun `zoomTo holds the timeline time under the focal point still`() =
    runComposeUiTest {
      lateinit var state: TimelineState
      setContent {
        state = rememberTimelineState(DURATION, initialZoom = TimelineZoom.of(3), tileWidth = pxToDp(TILE_WIDTH_PX))
        strip(state)
      }

      state.listState.scrollStripTo(state.grid, 160f)
      waitForIdle()

      state.zoomTo(TimelineZoom.of(4), focusViewportPx = 100f)
      waitForIdle()

      state.zoom shouldBe TimelineZoom.of(4)
      state.scrollPx() shouldBe 420f
    }

  private fun ComposeUiTest.settle() {
    waitForIdle()
    mainClock.advanceTimeBy(REFIT_SETTLE.inWholeMilliseconds + 100)
    waitForIdle()
  }

  private companion object {
    val DURATION = 60.seconds
    const val TILE_WIDTH_PX = 46
  }
}

@Composable
internal fun pxToDp(px: Int): Dp = with(LocalDensity.current) { px.toDp() }

@Composable
internal fun strip(
  state: TimelineState,
  widthPx: Float = 400f,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current
  val width = with(density) { widthPx.toDp() }
  Box(modifier.size(width = width, height = 72.dp)) {
    LazyRow(Modifier.fillMaxWidth(), state = state.listState) {
      items(state.grid.count) { index ->
        val tileWidth = with(density) { state.grid.tileWidthPxAt(index).toDp() }
        Box(Modifier.width(tileWidth).fillMaxHeight().background(Color.DarkGray))
      }
    }
  }
}

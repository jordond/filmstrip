package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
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
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.sourceLengthOf
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
class TimelineTrimTest {
  @Test
  fun `a host constraint written as a lambda corrects the drag`() =
    runComposeUiTest {
      val scale = TimelineScale(20.seconds, PIXELS_PER_SECOND)
      var range by mutableStateOf(TimeRange(Duration.ZERO, 20.seconds))
      val toWholeSeconds =
        TrimConstraint { proposed, _, _ ->
          TimeRange(((proposed.start.inWholeMilliseconds + 500) / 1000).seconds, proposed.endExclusive)
        }

      setContent {
        Box(Modifier.size(width = 400.dp, height = 72.dp)) {
          TimelineTrim(
            range = range,
            scale = scale,
            onRangeChange = { range = it },
            constraint = toWholeSeconds,
          )
        }
      }

      onRoot().performTouchInput {
        down(Offset(0f, 36f))
        advanceEventTime(16L)
        moveBy(Offset(STEP_PX, 0f))
        advanceEventTime(16L)
        moveBy(Offset(STEP_PX, 0f))
      }
      waitForIdle()

      range.start shouldBeGreaterThan Duration.ZERO
      (range.start.inWholeMilliseconds % 1000) shouldBe 0L
    }

  @Test
  fun `a drag at a speed writes the shared source length of what it moved`() =
    runComposeUiTest {
      val speed = 0.7
      val sourceEnd = 20.seconds
      val scale = TimelineScale(outputLengthOf(sourceEnd, speed), PIXELS_PER_SECOND)
      var range by mutableStateOf(TimeRange(Duration.ZERO, sourceEnd))

      setContent {
        Box(Modifier.size(width = 400.dp, height = 72.dp)) {
          TimelineTrim(
            range = range,
            scale = scale,
            onRangeChange = { range = it },
            constraint = TrimConstraint.MinDuration(1.seconds),
            speed = ClipSpeed.Constant(speed),
          )
        }
      }

      onRoot().performTouchInput {
        down(Offset(0f, 36f))
        advanceEventTime(16L)
        moveBy(Offset(STEP_PX, 0f))
      }
      waitForIdle()
      val afterSlop = range.start

      onRoot().performTouchInput {
        advanceEventTime(16L)
        moveBy(Offset(STEP_PX, 0f))
      }
      waitForIdle()
      val moved = range.start - afterSlop

      ((moved - sourceLengthOf(scale.timeAt(STEP_PX), speed)).absoluteValue <= DRAG_TOLERANCE).shouldBeTrue()
      moved shouldBeLessThan scale.timeAt(STEP_PX)
    }

  @Test
  fun `a drag keeps accumulating after its first step`() =
    runComposeUiTest {
      val scale = TimelineScale(DURATION, PIXELS_PER_SECOND)
      var range by mutableStateOf(TimeRange(Duration.ZERO, 20.seconds))

      setContent {
        Box(Modifier.size(width = 400.dp, height = 72.dp)) {
          TimelineTrim(
            range = range,
            scale = scale,
            onRangeChange = { range = it },
            constraint = TrimConstraint.MinDuration(1.seconds),
          )
        }
      }

      onRoot().performTouchInput {
        down(Offset(0f, 36f))
        advanceEventTime(16L)
        moveTo(Offset(150f, 36f))
      }
      waitForIdle()
      val afterSlop = range.start

      onRoot().performTouchInput {
        advanceEventTime(16L)
        moveBy(Offset(100f, 0f))
        up()
      }
      waitForIdle()

      ((range.start - afterSlop) - 1.seconds).absoluteValue shouldBeLessThan 2.milliseconds
    }

  @Test
  fun `a drag started after a zoom reports against the scale it was drawn at`() =
    runComposeUiTest {
      var pixelsPerSecond by mutableStateOf(PIXELS_PER_SECOND)
      var range by mutableStateOf(TimeRange(HANDLE_TIME, 20.seconds))

      setContent {
        Box(Modifier.size(width = 400.dp, height = 72.dp)) {
          TimelineTrim(
            range = range,
            scale = TimelineScale(DURATION, pixelsPerSecond),
            onRangeChange = { range = it },
            constraint = TrimConstraint.MinDuration(1.seconds),
          )
        }
      }

      onRoot().performTouchInput {
        down(Offset(HANDLE_X, HANDLE_Y))
        advanceEventTime(16L)
        up()
      }
      waitForIdle()

      pixelsPerSecond = ZOOMED_PIXELS_PER_SECOND
      waitForIdle()

      onRoot().performTouchInput {
        down(Offset(ZOOMED_HANDLE_X, HANDLE_Y))
        advanceEventTime(16L)
        moveTo(Offset(ZOOMED_HANDLE_X + DRAG_PX, HANDLE_Y))
        up()
      }
      waitForIdle()

      range.start shouldBeGreaterThan HANDLE_TIME
      range.start shouldBeLessThanOrEqualTo HANDLE_TIME + DRAG_LIMIT
    }

  private companion object {
    val DURATION = 30.seconds
    const val STEP_PX = 70f
    val DRAG_TOLERANCE = 1.milliseconds
    const val PIXELS_PER_SECOND = 100f
    const val ZOOMED_PIXELS_PER_SECOND = 200f

    val HANDLE_TIME = 1.seconds
    const val HANDLE_X = 100f
    const val ZOOMED_HANDLE_X = 200f
    const val HANDLE_Y = 36f

    const val DRAG_PX = 80f
    val DRAG_LIMIT = (DRAG_PX / ZOOMED_PIXELS_PER_SECOND).toDouble().seconds
  }
}

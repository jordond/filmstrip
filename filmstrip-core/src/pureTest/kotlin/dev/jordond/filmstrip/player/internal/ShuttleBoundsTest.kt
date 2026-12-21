package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class ShuttleBoundsTest {
  @Test
  fun `the bounds are the first and last frames of the composition`() {
    val bounds = shuttleBoundsOf(10.seconds, frameRate = FrameRate.of(30), playbackRange = null)

    bounds.start shouldBe 0.seconds
    bounds.endInclusive shouldBe outputSlotTime(299, FrameRate.of(30))
  }

  @Test
  fun `the bounds are the first and last frames a playback range plays`() {
    val inside = shuttleBoundsOf(10.seconds, FrameRate.of(30), TimeRange.of(2.seconds, 4.seconds))
    val open = shuttleBoundsOf(10.seconds, FrameRate.of(30), TimeRange.from(7.seconds))
    val past = shuttleBoundsOf(10.seconds, FrameRate.of(30), TimeRange.of(8.seconds, 25.seconds))

    inside shouldBe outputSlotTime(60, FrameRate.of(30))..outputSlotTime(119, FrameRate.of(30))
    open shouldBe outputSlotTime(210, FrameRate.of(30))..outputSlotTime(299, FrameRate.of(30))
    past shouldBe outputSlotTime(240, FrameRate.of(30))..outputSlotTime(299, FrameRate.of(30))
  }

  @Test
  fun `a playback range starting past the end leaves the whole composition`() {
    val bounds = shuttleBoundsOf(10.seconds, FrameRate.of(30), TimeRange.from(12.seconds))

    bounds shouldBe 0.seconds..outputSlotTime(299, FrameRate.of(30))
  }
}

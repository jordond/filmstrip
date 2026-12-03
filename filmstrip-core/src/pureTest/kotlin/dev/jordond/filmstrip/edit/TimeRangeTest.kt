package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

class TimeRangeTest {
  @Test
  fun aHalfOpenRangeIsTheTimeRangeOfItsBounds() {
    TimeRange(2.seconds..<8.seconds) shouldBe TimeRange(2.seconds, 8.seconds)
  }

  @Test
  fun aHalfOpenRangeHoldsItsMiddleAndLastNanosecondButNotItsEnd() {
    val range = TimeRange(2.seconds..<8.seconds)

    (5.seconds in range) shouldBe true
    (8.seconds - 1.nanoseconds in range) shouldBe true
    (8.seconds in range) shouldBe false
  }

  @Test
  fun aClipTrimmedToAHalfOpenRangeLastsItsLength() {
    val clip = clipOf(MediaSource.ofPath("a.mp4")) { trim(2.seconds..<8.seconds) }

    clip.duration shouldBe 6.seconds
  }
}

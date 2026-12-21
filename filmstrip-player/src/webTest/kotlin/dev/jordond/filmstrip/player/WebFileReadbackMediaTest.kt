package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.contract.contractTest
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class WebFileReadbackMediaTest {
  @Test
  fun `a one frame file with no audio reads back at the rate it was written at`() =
    contractTest {
      val base = webFixtureComposition()
      val oneFrame = base.withClips(base.clips.map { it.withTrim(TimeRange.of(Duration.ZERO, 1.seconds / FAST_RATE)) })

      val file = webExported(oneFrame, frameRate = FrameRate.of(FAST_RATE))

      file.frameRate shouldBe FrameRate.of(FAST_RATE)
      webFileFrame(file, Duration.ZERO).size shouldBe FIXTURE_FRAME
    }

  private companion object {
    const val FAST_RATE = FIXTURE_FRAME_RATE * 2
  }
}
